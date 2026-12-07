package main

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"log"
	"net/http"
	"net/url"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"

	"github.com/gorilla/websocket"
	"github.com/jackc/pgx/v5/pgxpool"
	"nexa/wire/internal/api"
	"nexa/wire/internal/auth"
	"nexa/wire/internal/connection"
	"nexa/wire/internal/connections"
	"nexa/wire/internal/database"
	"nexa/wire/internal/fcm"
	"nexa/wire/internal/follows"
	"nexa/wire/internal/groups"
	"nexa/wire/internal/identity"
	"nexa/wire/internal/media"
	"nexa/wire/internal/prekey"
	"nexa/wire/internal/queue"
	"nexa/wire/internal/ratelimit"
	"nexa/wire/internal/signaling"
	"nexa/wire/internal/status"
	"nexa/wire/internal/wire"
)

var upgrader = websocket.Upgrader{
	ReadBufferSize:  1024 * 64,
	WriteBufferSize: 1024 * 64,
	CheckOrigin: func(r *http.Request) bool {
		// Allow all origins for mobile WebSocket clients
		return true
	},
}

func main() {
	startTime := time.Now()

	port := os.Getenv("PORT")
	if port == "" {
		port = "8080"
	}

	env := strings.ToLower(os.Getenv("APP_ENV"))
	if env == "" {
		env = strings.ToLower(os.Getenv("ENV"))
	}
	isProduction := env == "production"

	// Fail fast when phone protection secrets are missing. Production has no
	// fallback key: starting without PHONE_HMAC_KEY/PHONE_ENC_KEY would make
	// phone lookups silently unavailable.
	if err := identity.ValidatePhoneCryptoConfig(); err != nil {
		log.Fatalf("[Server] CRITICAL: phone protection is not configured: %v", err)
	}

	// Fail fast when the OTP HMAC pepper is missing in production. The dev
	// fallback pepper is deliberately never accepted when APP_ENV=production.
	if err := auth.ValidateOtpConfig(isProduction); err != nil {
		log.Fatalf("[Server] CRITICAL: OTP configuration is invalid: %v", err)
	}

	redisAddr := os.Getenv("REDIS_ADDR")
	if redisAddr == "" {
		redisAddr = "localhost:6379"
	}
	redisPassword := os.Getenv("REDIS_PASSWORD")

	log.Println("==================================================")
	log.Println("   NEXA Blind-Postman Relay Server (Zero-Disk)   ")
	log.Println("   + Identity, Auth, FCM & Multi-Device Sync     ")
	log.Printf("   Environment: %s (Production: %v)\n", env, isProduction)
	log.Println("==================================================")

	// 1. Initialize Ephemeral Redis Queue Buffer (24h TTL)
	buffer, err := queue.NewRedisBuffer(redisAddr, redisPassword)
	if err != nil {
		log.Fatalf("[Server] Failed to initialize buffer: %v", err)
	}
	defer buffer.Close()

	if buffer.IsDegraded() {
		if isProduction {
			log.Fatalf("[Server] CRITICAL: Ephemeral Redis Queue Buffer failed in production! Operating in degraded mode is rejected. Aborting startup.")
		}
		log.Println("[Server] WARNING: Buffer is running in DEGRADED in-memory RAM fallback mode.")
	} else {
		log.Println("[Server] Ephemeral Redis Queue Buffer initialized successfully.")
	}

	// 2. Initialize Persistence: PostgreSQL with fallback to file-backed JSON Store
	var identityRepo identity.IdentityRepository
	var pgPool *pgxpool.Pool
	var dbStatus = "DISABLED"

	databaseURL := strings.TrimSpace(os.Getenv("DATABASE_URL"))
	if databaseURL != "" {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		dbConfig := database.DefaultConfig(databaseURL)
		pool, err := database.NewPool(ctx, dbConfig)
		cancel()
		if err != nil {
			log.Printf("[Server] ERROR: Failed to connect to PostgreSQL: %v", err)
			dbStatus = "CONNECTION_FAILED"
		} else {
			pgPool = pool
			// Apply database migrations
			migCtx, migCancel := context.WithTimeout(context.Background(), 30*time.Second)
			if err := database.RunMigrations(migCtx, pool); err != nil {
				log.Fatalf("[Server] CRITICAL: Failed to apply database migrations: %v", err)
			}
			if _, err := database.BackfillPhoneProtection(migCtx, pool); err != nil {
				log.Fatalf("[Server] CRITICAL: Failed to backfill phone protection: %v", err)
			}
			migCancel()

			pgRepo := database.NewPostgresRepository(pool)
			identityRepo = pgRepo
			dbStatus = "CONNECTED"

			// If legacy JSON identity store exists, run safe one-time migration
			identityStorePath := os.Getenv("IDENTITY_STORE_PATH")
			if identityStorePath == "" {
				identityStorePath = "data/identity_store.json"
			}
			migrator := identity.NewMigrator(identityStorePath, pgRepo)
			migRes, err := migrator.Migrate(context.Background())
			if err != nil {
				log.Printf("[Server] WARNING: Identity migration error: %v", err)
			} else if migRes != nil && migRes.AccountsMigrated > 0 {
				log.Printf("[Server] Identity migration completed: %d accounts migrated. Fingerprint: %s",
					migRes.AccountsMigrated, migRes.TargetFingerprint)
			}
		}
	}

	if identityRepo == nil {
		if isProduction {
			log.Fatalf("[Server] CRITICAL: PostgreSQL identity repository connection failed or unconfigured in production! Aborting startup.")
		}
		identityStorePath := os.Getenv("IDENTITY_STORE_PATH")
		if identityStorePath == "" {
			identityStorePath = "data/identity_store.json"
		}
		log.Printf("[Server] Running with file-backed JSON identity store: %s", identityStorePath)
		jsonStore, err := identity.NewStore(identityStorePath)
		if err != nil {
			log.Fatalf("[Server] Failed to initialize JSON identity store: %v", err)
		}
		identityRepo = jsonStore
		if dbStatus == "DISABLED" {
			dbStatus = "FALLBACK_JSON"
		}
	}
	defer identityRepo.Close()

	smsProvider := auth.GetDefaultSmsProvider()
	otpService := auth.NewOtpService(smsProvider)
	// Phase 3: share OTP records, cooldowns, auth tickets and rate limits across
	// instances. A nil client keeps dev/test on the in-memory fallback; production
	// fails closed inside the OTP service.
	otpService.SetDistributedState(buffer.GetClient(), isProduction)
	googleVerifier := auth.NewGoogleVerifier()
	authHandler := auth.NewAuthHandler(identityRepo, otpService, googleVerifier)
	authHandler.SetChallengeStore(auth.NewChallengeStore(buffer.GetClient()))
	authHandler.SetRedisClient(buffer.GetClient())
	authHandler.RegisterRoutes(http.DefaultServeMux)

	// 3. Initialize FCM Background Wake-Up Service (Cost: ₹0)
	fcmService := fcm.NewFcmService()

	// 4. Initialize in-memory concurrent Session Hub
	hub := connection.NewHub(buffer)
	hub.SetFcmService(fcmService)
	hub.SetIdentityStore(identityRepo)
	authHandler.SetSessionRevoker(hub)

	// Multi-instance Redis Pub/Sub cluster subscriber
	if buffer.GetClient() != nil {
		if err := hub.StartClusterSubscriber(context.Background(), buffer.GetClient()); err != nil {
			log.Printf("[Server] WARNING: Cluster subscriber startup error: %v", err)
		}
	}

	// Connections & Contacts Management
	var connRepo connections.ConnectionRepository
	if pgPool != nil {
		connRepo = connections.NewPostgresRepository(pgPool)
	} else {
		if isProduction {
			log.Fatalf("[Server] CRITICAL: PostgreSQL connections repository is unavailable in production! Aborting startup.")
		}
		connRepo = connections.NewMemoryRepository(identityRepo)
	}
	connHandler := connections.NewHandler(connRepo, identityRepo, hub)
	connHandler.RegisterRoutes(http.DefaultServeMux)
	authHandler.SetLookupPrivacyProvider(connRepo)

	// Privacy-First Follows Management
	var followRepo follows.FollowRepository
	if pgPool != nil {
		pgFollowRepo := follows.NewPostgresRepository(pgPool, identityRepo, connRepo)
		fCtx, fCancel := context.WithTimeout(context.Background(), 15*time.Second)
		if err := pgFollowRepo.EnsureSchema(fCtx); err != nil {
			log.Printf("[Server] WARNING: Failed to ensure follows schema: %v", err)
		}
		fCancel()
		followRepo = pgFollowRepo
	} else {
		followRepo = follows.NewMemoryRepository(identityRepo, connRepo)
	}
	relValidator := &compositeRelationshipValidator{
		connRepo:   connRepo,
		followRepo: followRepo,
	}
	hub.SetConnectionValidator(relValidator)
	followHandler := follows.NewHandler(followRepo, identityRepo, hub)
	followHandler.SetConnectionRemover(connRepo)
	followHandler.RegisterRoutes(http.DefaultServeMux)

	// Groups & Multi-User Group Sync Management
	var groupRepo groups.GroupRepository
	if pgPool != nil {
		pgGroupRepo := groups.NewPostgresRepository(pgPool, identityRepo)
		sCtx, sCancel := context.WithTimeout(context.Background(), 15*time.Second)
		if err := pgGroupRepo.EnsureSchema(sCtx); err != nil {
			log.Printf("[Server] WARNING: Failed to ensure groups schema: %v", err)
		}
		sCancel()
		groupRepo = pgGroupRepo
	} else {
		groupRepo = groups.NewMemoryRepository(identityRepo)
	}
	hub.SetGroupProvider(groupRepo)
	groupHandler := groups.NewHandler(groupRepo, identityRepo, hub)
	hub.SetTypingMaskProvider(groupHandler.IsAnonymousAdminForTyping)

	// NEXA-exclusive per-group persona nicknames.
	personaStore := groups.NewPersonaStore(pgPool)
	if pgPool != nil {
		pCtx, pCancel := context.WithTimeout(context.Background(), 15*time.Second)
		if err := personaStore.EnsureSchema(pCtx); err != nil {
			log.Printf("[Server] WARNING: Failed to ensure group personas schema: %v", err)
		}
		pCancel()
	}
	groupHandler.SetPersonaStore(personaStore)
	groupHandler.RegisterRoutes(http.DefaultServeMux)

	// E2EE Prekey & Claim Management (Phase E Step 3)
	var prekeyRepo prekey.PrekeyRepository
	if pgPool != nil {
		prekeyRepo = prekey.NewPostgresPrekeyRepository(pgPool)
	} else {
		if isProduction {
			log.Fatalf("[Server] CRITICAL: PostgreSQL prekey repository is unavailable in production! Aborting startup.")
		}
		prekeyRepo = prekey.NewMemoryPrekeyRepository()
	}
	prekeyHandler := prekey.NewHandler(prekeyRepo, identityRepo)
	prekeyHandler.SetConnectionValidator(relValidator)
	if buffer.GetClient() != nil {
		prekeyHandler.SetRateLimiter(ratelimit.NewDistributedLimiter(buffer.GetClient(), isProduction))
	}
	prekeyHandler.RegisterRoutes(http.DefaultServeMux)

	// 5. Initialize WebRTC P2P Signaling Hub (Zero Cloud Storage, Ephemeral RAM)
	signalingHub := signaling.NewSignalingHub()
	ephemeralMediaStore := media.NewEphemeralBlobStore(media.DefaultTotalRamCap, []byte(os.Getenv("MEDIA_TICKET_SECRET")))

	// Group media lifecycle: delete the encrypted R2 blob the moment the last eligible recipient
	// downloads it or the 20-day buffer elapses. Metadata-only seeder rows survive for P2P pull.
	groupHandler.SetMediaPurger(func(objectID string) {
		ephemeralMediaStore.Purge(objectID)
		log.Printf("[GroupMedia] Purged ephemeral blob %s (ref-count/TTL reached). Zero bytes retained.", objectID)
	})

	// 24-Hour Personal & Group E2EE Status Engine (Zero permanent cloud storage)
	statusStore := status.NewStore()
	statusHandler := status.NewHandler(statusStore, identityRepo, relValidator, groupRepo, ephemeralMediaStore, hub)
	statusHandler.RegisterRoutes(http.DefaultServeMux)

	go func() {
		ticker := time.NewTicker(10 * time.Minute)
		defer ticker.Stop()
		for range ticker.C {
			if purged := groupHandler.PurgeExpiredGroupMedia(); purged > 0 {
				log.Printf("[GroupMedia] TTL sweep purged %d expired group media blobs", purged)
			}
			if removed := statusStore.PruneExpired(time.Now()); removed > 0 {
				log.Printf("[Status24h] TTL sweep purged %d expired status ring entries", removed)
			}
		}
	}()

	// 6. Register Messaging WebSocket Endpoint
	http.HandleFunc("/ws", func(w http.ResponseWriter, r *http.Request) {
		nxId := r.URL.Query().Get("nx_id")
		if nxId == "" {
			http.Error(w, "Missing nx_id query parameter", http.StatusBadRequest)
			return
		}
		deviceId := r.URL.Query().Get("device_id")

		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			log.Printf("[Server] WebSocket upgrade failed: %v", err)
			return
		}

		session := connection.NewClientSession(hub, conn, nxId, deviceId)

		go session.WritePump()
		go session.ReadPump()

		// Dispatch Ed25519 authentication challenge (60s strict TTL)
		if err := session.SendChallenge(); err != nil {
			log.Printf("[Server] Failed to dispatch auth challenge to %s: %v", nxId, err)
			session.CloseWithUnauthorized("Challenge dispatch failed")
			return
		}
	})

	// 7. Register WebRTC P2P Signaling WebSocket Endpoint (VULN-01 Hardened)
	http.HandleFunc("/ws/signaling", func(w http.ResponseWriter, r *http.Request) {
		nxId := r.URL.Query().Get("nx_id")
		if nxId == "" {
			http.Error(w, "Missing nx_id query parameter", http.StatusBadRequest)
			return
		}

		token := r.URL.Query().Get("token")
		if token == "" {
			authHeader := r.Header.Get("Authorization")
			if strings.HasPrefix(authHeader, "Bearer ") {
				token = strings.TrimSpace(strings.TrimPrefix(authHeader, "Bearer "))
			}
		}

		if token == "" {
			http.Error(w, "Unauthorized: missing session token", http.StatusUnauthorized)
			return
		}

		sess, ok := identityRepo.GetSession(token)
		if !ok || sess == nil || sess.IsRevoked || (sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt) {
			http.Error(w, "Unauthorized: invalid or expired session", http.StatusUnauthorized)
			return
		}

		if sess.NxID != nxId {
			http.Error(w, "Forbidden: session token does not match nx_id", http.StatusForbidden)
			return
		}

		if sess.DeviceID != "" {
			if dev, found := identityRepo.GetDevice(sess.DeviceID); found && (dev.IsRevoked || dev.NxID != sess.NxID) {
				http.Error(w, "Unauthorized: device revoked", http.StatusUnauthorized)
				return
			}
		}

		conn, err := upgrader.Upgrade(w, r, nil)
		if err != nil {
			log.Printf("[Signaling] WebSocket upgrade failed: %v", err)
			return
		}

		session := signaling.NewSignalingSession(signalingHub, conn, nxId)
		signalingHub.Register(session)

		go session.WritePump()
		go session.ReadPump()
	})

	// 8. Register DTN Opportunistic Cloud Dump Endpoint
	dtnHandler := api.NewDtnHandler(hub)
	http.HandleFunc("/api/v1/relay/opportunistic-dump", dtnHandler.HandleOpportunisticDump)

	// 8a. Authenticated Background Sync Mailbox Pull & Presence Status Endpoints
	authenticateBearer := func(r *http.Request) (string, bool) {
		authHeader := r.Header.Get("Authorization")
		if !strings.HasPrefix(authHeader, "Bearer ") {
			return "", false
		}
		token := strings.TrimSpace(strings.TrimPrefix(authHeader, "Bearer "))
		if token == "" {
			return "", false
		}
		sess, ok := identityRepo.GetSession(token)
		if !ok || sess == nil || sess.IsRevoked || (sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt) {
			return "", false
		}
		return sess.NxID, true
	}

	http.HandleFunc("/api/v1/messages/pending", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		nxId, ok := authenticateBearer(r)
		if !ok {
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		packets, err := hub.ClaimPendingForHTTP(r.Context(), nxId, 50)
		if err != nil {
			http.Error(w, "Failed to claim pending packets", http.StatusInternalServerError)
			return
		}
		if packets == nil {
			packets = []connection.HTTPPendingPacket{}
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"packets": packets,
			"count":   len(packets),
		})
	})

	http.HandleFunc("/api/v1/messages/pending/ack", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		nxId, ok := authenticateBearer(r)
		if !ok {
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		var req struct {
			PacketIDs []string `json:"packet_ids"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Invalid JSON payload", http.StatusBadRequest)
			return
		}
		acked, err := hub.AckPendingForHTTP(r.Context(), nxId, req.PacketIDs)
		if err != nil {
			http.Error(w, "Failed to acknowledge pending packets", http.StatusInternalServerError)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"acknowledged": acked,
		})
	})

	http.HandleFunc("/api/v1/presence/status", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodGet {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		viewerNxId, ok := authenticateBearer(r)
		if !ok {
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		targetNxId := strings.TrimSpace(r.URL.Query().Get("nx_id"))
		if targetNxId == "" {
			http.Error(w, "Missing nx_id query parameter", http.StatusBadRequest)
			return
		}
		isOnline, status, offlineMode, allowed := hub.QueryPeerPresenceHTTP(r.Context(), viewerNxId, targetNxId)
		statusStr := "OFFLINE"
		if status == wire.PresenceStatus_PRESENCE_ONLINE {
			statusStr = "ONLINE"
		} else if status == wire.PresenceStatus_PRESENCE_HIDDEN {
			statusStr = "HIDDEN"
		}
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"nx_id":        targetNxId,
			"is_online":    isOnline && allowed,
			"status":       statusStr,
			"offline_mode": offlineMode,
			"allowed":      allowed,
			"last_seen_ms": hub.QueryPeerLastSeenMs(r.Context(), viewerNxId, targetNxId),
			"timestamp":    time.Now().UnixMilli(),
		})
	})

	http.HandleFunc("/api/v1/users/privacy/presence", func(w http.ResponseWriter, r *http.Request) {
		nxId, ok := authenticateBearer(r)
		if !ok {
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		switch r.Method {
		case http.MethodGet:
			policy := hub.GetPresencePrivacyPolicy(nxId)
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(policy)
		case http.MethodPatch, http.MethodPost:
			var req connection.PresencePrivacyPolicy
			if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
				http.Error(w, "Invalid JSON body", http.StatusBadRequest)
				return
			}
			hub.SetPresencePrivacyPolicy(nxId, req)
			hub.RebroadcastPrivacyUpdate(nxId)
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(hub.GetPresencePrivacyPolicy(nxId))
		default:
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		}
	})

	http.HandleFunc("/api/v1/users/privacy/typing", func(w http.ResponseWriter, r *http.Request) {
		nxId, ok := authenticateBearer(r)
		if !ok {
			http.Error(w, "Unauthorized", http.StatusUnauthorized)
			return
		}
		switch r.Method {
		case http.MethodGet:
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(map[string]interface{}{
				"typing_indicators_enabled": hub.GetTypingPrivacy(nxId),
			})
		case http.MethodPatch, http.MethodPost:
			var req struct {
				TypingIndicatorsEnabled bool `json:"typing_indicators_enabled"`
			}
			if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
				http.Error(w, "Invalid JSON body", http.StatusBadRequest)
				return
			}
			hub.SetTypingPrivacy(nxId, req.TypingIndicatorsEnabled)
			w.Header().Set("Content-Type", "application/json")
			json.NewEncoder(w).Encode(map[string]interface{}{
				"typing_indicators_enabled": hub.GetTypingPrivacy(nxId),
			})
		default:
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		}
	})

	// 8b. Register Call Status Endpoint (Stale Wake-Up Race Guard)
	http.HandleFunc("/api/v1/calls/", func(w http.ResponseWriter, r *http.Request) {
		path := strings.TrimPrefix(r.URL.Path, "/api/v1/calls/")
		parts := strings.Split(path, "/")
		if len(parts) != 2 || parts[1] != "status" || r.Method != http.MethodGet {
			http.NotFound(w, r)
			return
		}
		callId := parts[0]
		status := hub.GetCallStatus(callId)
		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"call_id":   callId,
			"status":    status,
			"timestamp": time.Now().UnixMilli(),
		})
	})

	// 9. Register Root & Health Diagnostics Endpoints
	http.HandleFunc("/favicon.ico", func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})

	http.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/" {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("Content-Type", "application/json")
		redisStatus := "CONNECTED"
		if buffer.IsDegraded() {
			redisStatus = "DEGRADED_IN_MEMORY"
		}
		json.NewEncoder(w).Encode(map[string]interface{}{
			"service":  "NEXA Blind-Postman Relay Server",
			"status":   "UP",
			"database": dbStatus,
			"redis":    redisStatus,
			"mode":     "Ephemeral-RAM-Only",
			"version":  "1.0",
			"endpoints": []string{
				"/health", "/api/v1/telemetry/metrics", "/api/v1/telemetry/batch",
				"/api/v1/media/upload-ticket", "/api/v1/media/purge-ack", "/ws", "/ws/signaling", "/api/v1/calls/{call_id}/status",
				"/api/v1/media/ephemeral-upload/init", "/api/v1/media/ephemeral-upload/chunk", "/api/v1/media/ephemeral-upload/complete",
				"/api/v1/media/refresh-url", "/api/v1/groups/media/register", "/api/v1/groups/media/downloaded", "/api/v1/groups/media/seeders",
				"/api/v1/messages/pending", "/api/v1/messages/pending/ack", "/api/v1/presence/status",
				"/api/v1/auth/otp/request", "/api/v1/auth/otp/verify", "/api/v1/auth/initiate-reverse-sms", "/api/v1/auth/verification-status", "/api/v1/webhooks/sms-inbound",
				"/api/v1/users/discover", "/api/v1/connections/request", "/api/v1/connections/requests/incoming", "/api/v1/connections/requests/outgoing",
				"/api/v1/connections/requests/accept", "/api/v1/connections/requests/reject", "/api/v1/connections/requests/cancel",
				"/api/v1/connections", "/api/v1/connections/remove", "/api/v1/users/block", "/api/v1/users/unblock", "/api/v1/users/blocked",
				"/api/v1/groups", "/api/v1/groups/my", "/api/v1/groups/members/add", "/api/v1/groups/permissions", "/api/v1/groups/info",
				"/api/v1/groups/power/settings", "/api/v1/groups/topics/create", "/api/v1/groups/admin/badge", "/api/v1/groups/members/restrict",
				"/api/v1/groups/invites/pending", "/api/v1/groups/invites/respond",
				"/api/v1/users/identity-key", "/api/v1/users/prekeys/signed", "/api/v1/users/prekeys/one-time", "/api/v1/users/prekey", "/api/v1/prekeys/claim",
			},
			"timestamp": time.Now().UnixMilli(),
		})
	})

	http.HandleFunc("/health", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		redisStatus := "CONNECTED"
		if buffer.IsDegraded() {
			redisStatus = "DEGRADED_IN_MEMORY"
		}
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":    "UP",
			"database":  dbStatus,
			"redis":     redisStatus,
			"mode":      "Ephemeral-RAM-Only",
			"dtnBridge": "Active",
			"diskUsage": "0 Bytes (Zero-Disk)",
			"timestamp": time.Now().UnixMilli(),
		})
	})

	http.HandleFunc("/api/v1/telemetry/metrics", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		metrics := hub.GetTelemetryMetrics()
		metrics["uptime_seconds"] = time.Since(startTime).Seconds()
		metrics["status"] = "HEALTHY"
		json.NewEncoder(w).Encode(metrics)
	})

	http.HandleFunc("/api/v1/telemetry/batch", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		// Enforce maximum body size 512 KB to prevent memory exhaustion
		r.Body = http.MaxBytesReader(w, r.Body, 512*1024)
		body, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, "Payload too large or unreadable", http.StatusBadRequest)
			return
		}
		if len(body) == 0 {
			http.Error(w, "Empty telemetry payload", http.StatusBadRequest)
			return
		}

		hub.RecordTelemetryBatch(1)

		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":            "INGESTED",
			"bytes_received":    len(body),
			"content_type":      r.Header.Get("Content-Type"),
			"compliance_policy": "IT Rules 2021 Safe-Audit (Zero-Plaintext)",
			"timestamp":         time.Now().UnixMilli(),
		})
	})

	http.HandleFunc("/api/v1/media/upload-ticket", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}

		// Enforce authentication via Bearer session token
		authHeader := r.Header.Get("Authorization")
		sessionToken := strings.TrimSpace(strings.TrimPrefix(authHeader, "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		sess, ok := identityRepo.GetSession(sessionToken)
		if !ok || sess == nil || sess.IsRevoked || (sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt) {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}
		if sess.DeviceID != "" {
			if dev, found := identityRepo.GetDevice(sess.DeviceID); found && (dev.IsRevoked || dev.NxID != sess.NxID) {
				http.Error(w, "Unauthorized: session device revoked", http.StatusUnauthorized)
				return
			}
		}

		// Enforce maximum body size 64 KB to prevent JSON DOS
		r.Body = http.MaxBytesReader(w, r.Body, 64*1024)

		var req struct {
			NxId       string `json:"nx_id"`
			SizeBytes  int64  `json:"size_bytes"`
			CipherHash string `json:"cipher_hash"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Invalid JSON body", http.StatusBadRequest)
			return
		}

		// Bind req.NxId to authenticated caller identity to prevent IDOR spoofing
		if req.NxId != "" && req.NxId != sess.NxID {
			http.Error(w, "Forbidden: cannot request ticket for another NX-ID", http.StatusForbidden)
			return
		}
		req.NxId = sess.NxID

		// Max size gate: 100 MB ceiling over cloud fallback
		const maxCloudBytes = 100 * 1024 * 1024
		if req.SizeBytes > maxCloudBytes {
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusBadRequest)
			json.NewEncoder(w).Encode(map[string]interface{}{
				"error":             "File too large for cloud fallback (>100MB). Direct P2P transfer required.",
				"max_allowed_bytes": maxCloudBytes,
			})
			return
		}

		now := time.Now().Unix()
		expiresAt := now + 900
		objectKey := fmt.Sprintf("ephemeral/%s/%d_%s.enc", req.NxId, now, req.CipherHash)
		var uploadUrl string
		if r2Base := strings.TrimRight(os.Getenv("R2_PUBLIC_BASE_URL"), "/"); r2Base != "" {
			uploadUrl = fmt.Sprintf("%s/%s?ticket=%d&hash=%s", r2Base, objectKey, expiresAt, req.CipherHash)
		} else {
			scheme := "http"
			if proto := r.Header.Get("X-Forwarded-Proto"); proto != "" {
				scheme = strings.Split(proto, ",")[0]
			} else if r.TLS != nil {
				scheme = "https"
			}
			sig := ephemeralMediaStore.SignTicket(objectKey, expiresAt, req.CipherHash)
			uploadUrl = fmt.Sprintf(
				"%s://%s/api/v1/media/blob?key=%s&exp=%d&hash=%s&sig=%s",
				scheme,
				r.Host,
				url.QueryEscape(objectKey),
				expiresAt,
				url.QueryEscape(req.CipherHash),
				sig,
			)
		}

		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":            "TICKET_ISSUED",
			"object_key":        objectKey,
			"upload_url":        uploadUrl,
			"expires_in_secs":   900,
			"max_allowed_bytes": maxCloudBytes,
			"ttl_policy":        "Ephemeral Mailbox (7-Day Auto-Purge / Immediate ACK Drop)",
			"timestamp":         time.Now().UnixMilli(),
		})
	})

	// Resumable (chunked) upload: a sender whose weak link drops at 45% continues from 45%.
	http.HandleFunc("/api/v1/media/ephemeral-upload/init", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		sessionToken := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		sess, ok := identityRepo.GetSession(sessionToken)
		if !ok || sess == nil || sess.IsRevoked {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}

		r.Body = http.MaxBytesReader(w, r.Body, 64*1024)
		var req struct {
			NxId       string `json:"nx_id"`
			SizeBytes  int64  `json:"size_bytes"`
			CipherHash string `json:"cipher_hash"`
			UploadId   string `json:"upload_id"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Invalid JSON body", http.StatusBadRequest)
			return
		}
		if req.NxId != "" && req.NxId != sess.NxID {
			http.Error(w, "Forbidden: cannot upload for another NX-ID", http.StatusForbidden)
			return
		}
		if req.CipherHash == "" {
			http.Error(w, "cipher_hash required", http.StatusBadRequest)
			return
		}

		w.Header().Set("Content-Type", "application/json")
		if req.UploadId != "" {
			if uploaded, expected, _, err := ephemeralMediaStore.UploadProgress(req.UploadId); err == nil {
				json.NewEncoder(w).Encode(map[string]interface{}{
					"status":           "RESUMED",
					"upload_id":        req.UploadId,
					"uploaded_bytes":   uploaded,
					"expected_bytes":   expected,
					"chunk_size_bytes": 512 * 1024,
				})
				return
			}
		}

		const maxCloudBytes = 100 * 1024 * 1024
		if req.SizeBytes > maxCloudBytes || req.SizeBytes <= 0 {
			w.WriteHeader(http.StatusBadRequest)
			json.NewEncoder(w).Encode(map[string]interface{}{
				"error":             "size_bytes must be between 1 and 100MB",
				"max_allowed_bytes": maxCloudBytes,
			})
			return
		}

		objectKey := fmt.Sprintf("ephemeral/%s/%d_%s.enc", sess.NxID, time.Now().Unix(), req.CipherHash)
		session, err := ephemeralMediaStore.BeginChunkedUpload(objectKey, req.CipherHash, req.SizeBytes)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		uploaded, expected, _, _ := ephemeralMediaStore.UploadProgress(session.ID())
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":           "UPLOAD_SESSION",
			"upload_id":        session.ID(),
			"uploaded_bytes":   uploaded,
			"expected_bytes":   expected,
			"chunk_size_bytes": 512 * 1024,
		})
	})

	http.HandleFunc("/api/v1/media/ephemeral-upload/chunk", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPut {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		sessionToken := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		if _, ok := identityRepo.GetSession(sessionToken); !ok {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}

		uploadID := r.URL.Query().Get("upload_id")
		offset, err := strconv.ParseInt(r.URL.Query().Get("offset"), 10, 64)
		if uploadID == "" || err != nil {
			http.Error(w, "upload_id and offset required", http.StatusBadRequest)
			return
		}
		r.Body = http.MaxBytesReader(w, r.Body, 2*1024*1024)
		chunk, err := io.ReadAll(r.Body)
		if err != nil {
			http.Error(w, "Failed to read chunk", http.StatusBadRequest)
			return
		}
		uploaded, err := ephemeralMediaStore.AppendChunk(uploadID, offset, chunk)
		w.Header().Set("Content-Type", "application/json")
		switch {
		case err == media.ErrUploadNotFound:
			http.Error(w, "Upload session not found or expired", http.StatusNotFound)
			return
		case err == media.ErrChunkOffsetMismatch:
			w.WriteHeader(http.StatusConflict)
			json.NewEncoder(w).Encode(map[string]interface{}{
				"error":          "offset_mismatch",
				"uploaded_bytes": uploaded,
			})
			return
		case err != nil:
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":         "CHUNK_STORED",
			"uploaded_bytes": uploaded,
		})
	})

	http.HandleFunc("/api/v1/media/ephemeral-upload/complete", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		sessionToken := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		if _, ok := identityRepo.GetSession(sessionToken); !ok {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}

		r.Body = http.MaxBytesReader(w, r.Body, 64*1024)
		var req struct {
			UploadId string `json:"upload_id"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.UploadId == "" {
			http.Error(w, "upload_id required", http.StatusBadRequest)
			return
		}

		objectKey, cipherHash, sizeBytes, err := ephemeralMediaStore.CompleteChunkedUpload(req.UploadId)
		if err != nil {
			if err == media.ErrUploadNotFound {
				http.Error(w, "Upload session not found or expired", http.StatusNotFound)
				return
			}
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}

		expiresAt := time.Now().Unix() + 900
		scheme := "http"
		if proto := r.Header.Get("X-Forwarded-Proto"); proto != "" {
			scheme = strings.Split(proto, ",")[0]
		} else if r.TLS != nil {
			scheme = "https"
		}
		var downloadURL string
		if r2Base := strings.TrimRight(os.Getenv("R2_PUBLIC_BASE_URL"), "/"); r2Base != "" {
			downloadURL = fmt.Sprintf("%s/%s", r2Base, objectKey)
		} else {
			sig := ephemeralMediaStore.SignTicket(objectKey, expiresAt, cipherHash)
			downloadURL = fmt.Sprintf(
				"%s://%s/api/v1/media/blob?key=%s&exp=%d&hash=%s&sig=%s",
				scheme, r.Host, url.QueryEscape(objectKey), expiresAt, url.QueryEscape(cipherHash), sig,
			)
		}

		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":      "STORED_EPHEMERAL",
			"object_key":  objectKey,
			"download_url": downloadURL,
			"size_bytes":  sizeBytes,
		})
	})

	// Fresh signed download URL after a 401/403 (expired window, VPN toggle, new IP).
	// Validation is cryptographic only (object key ownership + HMAC), never the client IP.
	http.HandleFunc("/api/v1/media/refresh-url", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}
		sessionToken := strings.TrimSpace(strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		sess, ok := identityRepo.GetSession(sessionToken)
		if !ok || sess == nil || sess.IsRevoked {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}

		r.Body = http.MaxBytesReader(w, r.Body, 64*1024)
		var req struct {
			ObjectKey string `json:"object_key"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil || req.ObjectKey == "" {
			http.Error(w, "object_key required", http.StatusBadRequest)
			return
		}
		if !strings.HasPrefix(req.ObjectKey, "ephemeral/"+sess.NxID+"/") {
			http.Error(w, "Forbidden: object does not belong to this NX-ID", http.StatusForbidden)
			return
		}
		cipherHash, err := ephemeralMediaStore.StoredCipherHash(req.ObjectKey)
		if err != nil {
			http.Error(w, "Ephemeral encrypted blob not found or purged", http.StatusNotFound)
			return
		}

		expiresAt := time.Now().Unix() + 900
		scheme := "http"
		if proto := r.Header.Get("X-Forwarded-Proto"); proto != "" {
			scheme = strings.Split(proto, ",")[0]
		} else if r.TLS != nil {
			scheme = "https"
		}
		var downloadURL string
		if r2Base := strings.TrimRight(os.Getenv("R2_PUBLIC_BASE_URL"), "/"); r2Base != "" {
			downloadURL = fmt.Sprintf("%s/%s", r2Base, req.ObjectKey)
		} else {
			sig := ephemeralMediaStore.SignTicket(req.ObjectKey, expiresAt, cipherHash)
			downloadURL = fmt.Sprintf(
				"%s://%s/api/v1/media/blob?key=%s&exp=%d&hash=%s&sig=%s",
				scheme, r.Host, url.QueryEscape(req.ObjectKey), expiresAt, url.QueryEscape(cipherHash), sig,
			)
		}

		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":          "URL_REFRESHED",
			"object_key":      req.ObjectKey,
			"download_url":    downloadURL,
			"expires_in_secs": 900,
		})
	})

	http.HandleFunc("/api/v1/media/blob", func(w http.ResponseWriter, r *http.Request) {
		q := r.URL.Query()
		key := q.Get("key")
		expStr := q.Get("exp")
		hashHex := q.Get("hash")
		sigHex := q.Get("sig")
		expUnix, err := strconv.ParseInt(expStr, 10, 64)
		if err != nil || !ephemeralMediaStore.VerifyTicket(key, expUnix, hashHex, sigHex, time.Now()) {
			http.Error(w, "Unauthorized: invalid or expired media ticket", http.StatusUnauthorized)
			return
		}

		rc := http.NewResponseController(w)
		_ = rc.SetReadDeadline(time.Now().Add(2 * time.Minute))
		_ = rc.SetWriteDeadline(time.Now().Add(2 * time.Minute))

		switch r.Method {
		case http.MethodPut:
			r.Body = http.MaxBytesReader(w, r.Body, media.MaxCloudFallbackBytes+1024)
			cipherBytes, err := io.ReadAll(r.Body)
			if err != nil {
				http.Error(w, "Failed to read encrypted blob or payload exceeds 100 MB", http.StatusBadRequest)
				return
			}
			ttl := media.DefaultBlobTTL
			if strings.HasPrefix(key, "status_24h/") {
				ttl = media.DefaultStatusTTL
				if int64(len(cipherBytes)) > media.MaxStatusMediaBytes {
					http.Error(w, "Status media blob exceeds 15 MB limit", http.StatusRequestEntityTooLarge)
					return
				}
			}
			if err := ephemeralMediaStore.Put(key, cipherBytes, hashHex, ttl); err != nil {
				http.Error(w, err.Error(), http.StatusBadRequest)
				return
			}
			w.Header().Set("Content-Type", "application/json")
			w.WriteHeader(http.StatusCreated)
			json.NewEncoder(w).Encode(map[string]interface{}{
				"status":     "STORED_EPHEMERAL_RAM",
				"object_key": key,
				"size_bytes": len(cipherBytes),
			})
		case http.MethodGet:
			data, err := ephemeralMediaStore.Get(key)
			if err != nil {
				http.Error(w, "Ephemeral encrypted blob not found or purged", http.StatusNotFound)
				return
			}
			w.Header().Set("Accept-Ranges", "bytes")
			// Byte-range support lets an interrupted receiver download resume instead of restarting at 0%.
			start, end, partial := parseByteRange(r.Header.Get("Range"), int64(len(data)))
			if partial {
				chunk := data[start : end+1]
				w.Header().Set("Content-Type", "application/octet-stream")
				w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, len(data)))
				w.Header().Set("Content-Length", strconv.Itoa(len(chunk)))
				w.WriteHeader(http.StatusPartialContent)
				_, _ = w.Write(chunk)
				return
			}
			w.Header().Set("Content-Type", "application/octet-stream")
			w.Header().Set("Content-Length", strconv.Itoa(len(data)))
			_, _ = w.Write(data)
		default:
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
		}
	})

	http.HandleFunc("/api/v1/media/purge-ack", func(w http.ResponseWriter, r *http.Request) {
		if r.Method != http.MethodPost {
			http.Error(w, "Method not allowed", http.StatusMethodNotAllowed)
			return
		}

		// Enforce authentication via Bearer session token
		authHeader := r.Header.Get("Authorization")
		sessionToken := strings.TrimSpace(strings.TrimPrefix(authHeader, "Bearer "))
		if sessionToken == "" {
			http.Error(w, "Unauthorized: session required", http.StatusUnauthorized)
			return
		}
		sess, ok := identityRepo.GetSession(sessionToken)
		if !ok || sess == nil || sess.IsRevoked || (sess.ExpiresAt > 0 && time.Now().UnixMilli() > sess.ExpiresAt) {
			http.Error(w, "Unauthorized: invalid or revoked session", http.StatusUnauthorized)
			return
		}
		if sess.DeviceID != "" {
			if dev, found := identityRepo.GetDevice(sess.DeviceID); found && (dev.IsRevoked || dev.NxID != sess.NxID) {
				http.Error(w, "Unauthorized: session device revoked", http.StatusUnauthorized)
				return
			}
		}

		// Enforce maximum body size 64 KB
		r.Body = http.MaxBytesReader(w, r.Body, 64*1024)

		var req struct {
			ObjectKey string `json:"object_key"`
			Recipient string `json:"recipient_nx_id"`
		}
		if err := json.NewDecoder(r.Body).Decode(&req); err != nil {
			http.Error(w, "Invalid JSON body", http.StatusBadRequest)
			return
		}

		ephemeralMediaStore.Purge(req.ObjectKey)
		log.Printf("[MediaPurge] Immediate ACK received for object %s. Zero bytes retained.", req.ObjectKey)

		w.Header().Set("Content-Type", "application/json")
		json.NewEncoder(w).Encode(map[string]interface{}{
			"status":         "PURGED",
			"object_key":     req.ObjectKey,
			"retained_bytes": 0,
			"storage_cost":   "₹0",
			"timestamp":      time.Now().UnixMilli(),
		})
	})

	addr := fmt.Sprintf(":%s", port)
	server := &http.Server{
		Addr:         addr,
		ReadTimeout:  15 * time.Second,
		WriteTimeout: 15 * time.Second,
	}

	go func() {
		log.Printf("[Server] Listening on ws://0.0.0.0%s/ws, ws://0.0.0.0%s/ws/signaling, REST Auth, and DTN Cloud Bridge", addr, addr)
		if err := server.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			log.Fatalf("[Server] HTTP server listen error: %v", err)
		}
	}()

	// Graceful shutdown
	quit := make(chan os.Signal, 1)
	signal.Notify(quit, syscall.SIGINT, syscall.SIGTERM)
	<-quit

	log.Println("[Server] Shutting down relay server...")
}

type compositeRelationshipValidator struct {
	connRepo   connections.ConnectionRepository
	followRepo follows.FollowRepository
}

func (c *compositeRelationshipValidator) IsBlocked(ctx context.Context, userA, userB string) (bool, error) {
	if c.connRepo != nil {
		return c.connRepo.IsBlocked(ctx, userA, userB)
	}
	return false, nil
}

func (c *compositeRelationshipValidator) IsConnected(ctx context.Context, userA, userB string) (bool, error) {
	if c.connRepo != nil {
		if ok, err := c.connRepo.IsConnected(ctx, userA, userB); err == nil && ok {
			return true, nil
		}
	}
	if c.followRepo != nil {
		if mutual, err := c.followRepo.IsMutualFollow(ctx, userA, userB); err == nil && mutual {
			return true, nil
		}
	}
	return false, nil
}
