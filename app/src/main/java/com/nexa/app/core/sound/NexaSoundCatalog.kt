package com.nexa.app.core.sound

import androidx.annotation.RawRes
import com.nexa.app.R
import com.nexa.app.data.local.preferences.SoundCategory

enum class SoundCatalogGroup(val label: String) {
    MESSAGES("Messages"),
    CALLS("Calls"),
    CONNECTION_REQUESTS("Connection Requests"),
    FILE_TRANSFERS("File Transfers"),
    NEARBY_MESH("Nearby & Mesh"),
    STATUS("Status"),
    NOTIFICATIONS("General Notifications"),
    CHIMES("Chimes & Ambient"),
    VIBRATION("Vibration & Haptic Cues")
}

data class NexaSoundTone(
    val id: String,
    val rawResName: String,
    @RawRes val rawResId: Int,
    val displayName: String,
    val group: SoundCatalogGroup,
    val subtitle: String,
    val isLoopingRingtone: Boolean = false
)

/**
 * Complete catalog of all 55 bundled NEXA audio tones in `res/raw/nexa_snd_*`.
 * Each sound is assigned a distinct, human-readable display name and mapped to its
 * corresponding category in Sound Settings.
 */
object NexaSoundCatalog {

    val allTones: List<NexaSoundTone> = listOf(
        // --- CALLS (15) ---
        NexaSoundTone(
            id = "calls_classic_pulse",
            rawResName = "nexa_snd_calls_call",
            rawResId = R.raw.nexa_snd_calls_call,
            displayName = "Classic Pulse",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Crisp classic NEXA ringtone",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_aurora_ring",
            rawResName = "nexa_snd_calls_universfield_ringtone_011_151762",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_011_151762,
            displayName = "Aurora Ring",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Luminous harmonic call melody",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_velvet_chime",
            rawResName = "nexa_snd_calls_universfield_ringtone_024_376907",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_024_376907,
            displayName = "Velvet Chime Ring",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Smooth atmospheric ring",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_clean_mobile",
            rawResName = "nexa_snd_calls_universfield_clean_mobile_tone_454836",
            rawResId = R.raw.nexa_snd_calls_universfield_clean_mobile_tone_454836,
            displayName = "Clean Mobile Ring",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Modern crisp mobile ringtone",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_warm_horizon",
            rawResName = "nexa_snd_calls_soundreality_phone_ringtone_normal_444775",
            rawResId = R.raw.nexa_snd_calls_soundreality_phone_ringtone_normal_444775,
            displayName = "Warm Horizon Ring",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Balanced warm stereo ring",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_vintage_desk",
            rawResName = "nexa_snd_calls_soynoviembre_classic_phone_ringtone_439034",
            rawResId = R.raw.nexa_snd_calls_soynoviembre_classic_phone_ringtone_439034,
            displayName = "Vintage Desk Phone",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Retro bell telephone cadence",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_mysterious_echo",
            rawResName = "nexa_snd_calls_universfield_mysterious_ringtone_494551",
            rawResId = R.raw.nexa_snd_calls_universfield_mysterious_ringtone_494551,
            displayName = "Mysterious Echo",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Deep ambient stealth ring",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_lunar_drift",
            rawResName = "nexa_snd_calls_universfield_ringtone_032_480574",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_032_480574,
            displayName = "Lunar Drift",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Calm nocturnal synth ring",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_prism_cascade",
            rawResName = "nexa_snd_calls_universfield_ringtone_055_494939",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_055_494939,
            displayName = "Prism Cascade",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Bright cascading arpeggio",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_cobalt_pulse",
            rawResName = "nexa_snd_calls_universfield_ringtone_064_496264",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_064_496264,
            displayName = "Cobalt Pulse",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Rhythmic digital ringtone",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_solaris_ring",
            rawResName = "nexa_snd_calls_universfield_ringtone_066_496266",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_066_496266,
            displayName = "Solaris Ring",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Vibrant warm synth loop",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_neon_wave",
            rawResName = "nexa_snd_calls_universfield_ringtone_068_496272",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_068_496272,
            displayName = "Neon Wave",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Crisp electronic wave ring",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_mirage_synth",
            rawResName = "nexa_snd_calls_universfield_ringtone_070_496271",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_070_496271,
            displayName = "Mirage Synth",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Gentle shimmering synth loop",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_starlight_melody",
            rawResName = "nexa_snd_calls_universfield_ringtone_126505",
            rawResId = R.raw.nexa_snd_calls_universfield_ringtone_126505,
            displayName = "Starlight Melody",
            group = SoundCatalogGroup.CALLS,
            subtitle = "Extended melodic call theme",
            isLoopingRingtone = true
        ),
        NexaSoundTone(
            id = "calls_urgent_signal",
            rawResName = "nexa_snd_calls_mixkit_urgent_simple_tone_loop_2976",
            rawResId = R.raw.nexa_snd_calls_mixkit_urgent_simple_tone_loop_2976,
            displayName = "Urgent Signal Loop",
            group = SoundCatalogGroup.CALLS,
            subtitle = "High-attention emergency cadence",
            isLoopingRingtone = true
        ),

        // --- MESSAGES (8) ---
        NexaSoundTone(
            id = "msg_crystal_bell",
            rawResName = "nexa_snd_messages_pwlpl_notification_bell_361840",
            rawResId = R.raw.nexa_snd_messages_pwlpl_notification_bell_361840,
            displayName = "Crystal Bell",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Pure bell chime for direct chats"
        ),
        NexaSoundTone(
            id = "msg_crisp_drop",
            rawResName = "nexa_snd_messages_freepalestine_loverespect_notification_sfx_12_598551",
            rawResId = R.raw.nexa_snd_messages_freepalestine_loverespect_notification_sfx_12_598551,
            displayName = "Crisp Drop",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Subtle liquid message tone"
        ),
        NexaSoundTone(
            id = "msg_silk_pluck",
            rawResName = "nexa_snd_messages_universfield_new_notification_017_352293",
            rawResId = R.raw.nexa_snd_messages_universfield_new_notification_017_352293,
            displayName = "Silk Pluck",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Soft plucked chime for chats"
        ),
        NexaSoundTone(
            id = "msg_glass_whisper",
            rawResName = "nexa_snd_messages_universfield_new_notification_023_494260",
            rawResId = R.raw.nexa_snd_messages_universfield_new_notification_023_494260,
            displayName = "Glass Whisper",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Minimal glass note for group chats"
        ),
        NexaSoundTone(
            id = "msg_emerald_confirm",
            rawResName = "nexa_snd_messages_vadim_makes_sound_modern_success_confirmation_notification_566072",
            rawResId = R.raw.nexa_snd_messages_vadim_makes_sound_modern_success_confirmation_notification_566072,
            displayName = "Emerald Confirm",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Modern two-note arrival chime"
        ),
        NexaSoundTone(
            id = "msg_bright_confirm",
            rawResName = "nexa_snd_messages_mixkit_correct_answer_tone_2870",
            rawResId = R.raw.nexa_snd_messages_mixkit_correct_answer_tone_2870,
            displayName = "Bright Confirm",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Clear upbeat message alert"
        ),
        NexaSoundTone(
            id = "msg_soft_swoosh",
            rawResName = "nexa_snd_messages_mixkit_software_interface_remove_2576",
            rawResId = R.raw.nexa_snd_messages_mixkit_software_interface_remove_2576,
            displayName = "Soft Swoosh",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Quiet UI pop chime"
        ),
        NexaSoundTone(
            id = "msg_cascade_bloom",
            rawResName = "nexa_snd_messages_universfield_ringtone_041_487906",
            rawResId = R.raw.nexa_snd_messages_universfield_ringtone_041_487906,
            displayName = "Cascade Bloom",
            group = SoundCatalogGroup.MESSAGES,
            subtitle = "Rich multi-note chat alert"
        ),

        // --- CONNECTION REQUESTS (2) ---
        NexaSoundTone(
            id = "conn_handshake_spark",
            rawResName = "nexa_snd_connection_request_freepalestine_loverespect_notification_sfx_29_598529",
            rawResId = R.raw.nexa_snd_connection_request_freepalestine_loverespect_notification_sfx_29_598529,
            displayName = "Handshake Spark",
            group = SoundCatalogGroup.CONNECTION_REQUESTS,
            subtitle = "Crisp encrypted invite alert"
        ),
        NexaSoundTone(
            id = "conn_vault_knock",
            rawResName = "nexa_snd_connection_request_freesoundeffects_notification_291232",
            rawResId = R.raw.nexa_snd_connection_request_freesoundeffects_notification_291232,
            displayName = "Vault Knock",
            group = SoundCatalogGroup.CONNECTION_REQUESTS,
            subtitle = "Double tap request notification"
        ),

        // --- FILE TRANSFERS (5) ---
        NexaSoundTone(
            id = "xfer_transfer_lift",
            rawResName = "nexa_snd_file_transfers_mixkit_software_interface_start_2574",
            rawResId = R.raw.nexa_snd_file_transfers_mixkit_software_interface_start_2574,
            displayName = "Transfer Lift",
            group = SoundCatalogGroup.FILE_TRANSFERS,
            subtitle = "Ascending cue when file transfer starts"
        ),
        NexaSoundTone(
            id = "xfer_bright_complete",
            rawResName = "nexa_snd_file_transfers_universfield_bright_notification_352449",
            rawResId = R.raw.nexa_snd_file_transfers_universfield_bright_notification_352449,
            displayName = "Bright Complete",
            group = SoundCatalogGroup.FILE_TRANSFERS,
            subtitle = "Verified completion chime"
        ),
        NexaSoundTone(
            id = "xfer_data_spark",
            rawResName = "nexa_snd_file_transfers_freesoundeffects_notification_291227",
            rawResId = R.raw.nexa_snd_file_transfers_freesoundeffects_notification_291227,
            displayName = "Data Spark",
            group = SoundCatalogGroup.FILE_TRANSFERS,
            subtitle = "Quick packet pulse"
        ),
        NexaSoundTone(
            id = "xfer_vault_lock",
            rawResName = "nexa_snd_file_transfers_freesoundeffects_notification_291229",
            rawResId = R.raw.nexa_snd_file_transfers_freesoundeffects_notification_291229,
            displayName = "Vault Lock",
            group = SoundCatalogGroup.FILE_TRANSFERS,
            subtitle = "Secure seal chime"
        ),
        NexaSoundTone(
            id = "xfer_shield_alert",
            rawResName = "nexa_snd_file_transfers_freesoundeffects_notification_291231",
            rawResId = R.raw.nexa_snd_file_transfers_freesoundeffects_notification_291231,
            displayName = "Shield Alert",
            group = SoundCatalogGroup.FILE_TRANSFERS,
            subtitle = "Attention cue for failed or blocked transfers"
        ),

        // --- NEARBY & MESH (1) ---
        NexaSoundTone(
            id = "mesh_radar",
            rawResName = "nexa_snd_nearby_mesh_freepalestine_loverespect_notification_chime_sfx_13_598586",
            rawResId = R.raw.nexa_snd_nearby_mesh_freepalestine_loverespect_notification_chime_sfx_13_598586,
            displayName = "Mesh Radar",
            group = SoundCatalogGroup.NEARBY_MESH,
            subtitle = "Sonar chime for nearby mesh peers"
        ),

        // --- STATUS (2) ---
        NexaSoundTone(
            id = "status_story_ripple",
            rawResName = "nexa_snd_status_freepalestine_loverespect_notification_chime_sfx_10_598583",
            rawResId = R.raw.nexa_snd_status_freepalestine_loverespect_notification_chime_sfx_10_598583,
            displayName = "Story Ripple",
            group = SoundCatalogGroup.STATUS,
            subtitle = "Soft ripple for new status updates"
        ),
        NexaSoundTone(
            id = "status_pure_sparkle",
            rawResName = "nexa_snd_status_olivia_parker_notification_sounds_modern_and_clean_demo_310469",
            rawResId = R.raw.nexa_snd_status_olivia_parker_notification_sounds_modern_and_clean_demo_310469,
            displayName = "Pure Sparkle",
            group = SoundCatalogGroup.STATUS,
            subtitle = "Clean sparkle for story replies & reactions"
        ),

        // --- CHIMES (New folder, 3) ---
        NexaSoundTone(
            id = "chime_silver_bell",
            rawResName = "nexa_snd_chimes_koiroylers_bell_notification_sound_1_355740",
            rawResId = R.raw.nexa_snd_chimes_koiroylers_bell_notification_sound_1_355740,
            displayName = "Silver Bell",
            group = SoundCatalogGroup.CHIMES,
            subtitle = "Crisp metallic bell chime"
        ),
        NexaSoundTone(
            id = "chime_vault_unlock",
            rawResName = "nexa_snd_chimes_mixkit_access_allowed_tone_2869",
            rawResId = R.raw.nexa_snd_chimes_mixkit_access_allowed_tone_2869,
            displayName = "Vault Unlock",
            group = SoundCatalogGroup.CHIMES,
            subtitle = "Positive cryptographic verification tone"
        ),
        NexaSoundTone(
            id = "chime_mystic_harp",
            rawResName = "nexa_snd_chimes_mixkit_arabian_mystery_harp_notification_2489",
            rawResId = R.raw.nexa_snd_chimes_mixkit_arabian_mystery_harp_notification_2489,
            displayName = "Mystic Harp",
            group = SoundCatalogGroup.CHIMES,
            subtitle = "Plucked harp accent"
        ),

        // --- GENERAL NOTIFICATIONS (18) ---
        NexaSoundTone(
            id = "notif_crystal_chime",
            rawResName = "nexa_snd_notification_freepalestine_loverespect_notification_chime_sfx_5_598581",
            rawResId = R.raw.nexa_snd_notification_freepalestine_loverespect_notification_chime_sfx_5_598581,
            displayName = "Crystal Chime",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Bright crystalline chime"
        ),
        NexaSoundTone(
            id = "notif_soft_pulse",
            rawResName = "nexa_snd_notification_universfield_new_notification_049_494249",
            rawResId = R.raw.nexa_snd_notification_universfield_new_notification_049_494249,
            displayName = "Soft Pulse",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Gentle ambient pulse"
        ),
        NexaSoundTone(
            id = "notif_cyber_ping",
            rawResName = "nexa_snd_notification_universfield_new_notification_034_485901",
            rawResId = R.raw.nexa_snd_notification_universfield_new_notification_034_485901,
            displayName = "Cyber Ping",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Short electronic ping"
        ),
        NexaSoundTone(
            id = "notif_gentle_drop",
            rawResName = "nexa_snd_notification_notification",
            rawResId = R.raw.nexa_snd_notification_notification,
            displayName = "Gentle Drop",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Minimal subtle waterdrop"
        ),
        NexaSoundTone(
            id = "notif_classic_chime",
            rawResName = "nexa_snd_notification_notification_tone",
            rawResId = R.raw.nexa_snd_notification_notification_tone,
            displayName = "Classic Chime",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Standard NEXA chime"
        ),
        NexaSoundTone(
            id = "notif_stereo_breeze",
            rawResName = "nexa_snd_notification_36505577_notification_smooth_modern_stereo_332449",
            rawResId = R.raw.nexa_snd_notification_36505577_notification_smooth_modern_stereo_332449,
            displayName = "Stereo Breeze",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Smooth modern stereo tone"
        ),
        NexaSoundTone(
            id = "notif_minimal_bubble",
            rawResName = "nexa_snd_notification_humordome_soft_ui_pop_light_minimal_click_451232",
            rawResId = R.raw.nexa_snd_notification_humordome_soft_ui_pop_light_minimal_click_451232,
            displayName = "Minimal Bubble",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Light soft pop click"
        ),
        NexaSoundTone(
            id = "notif_boutique_chime",
            rawResName = "nexa_snd_notification_koiroylers_shop_notification_355746",
            rawResId = R.raw.nexa_snd_notification_koiroylers_shop_notification_355746,
            displayName = "Boutique Chime",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Clean warm counter bell"
        ),
        NexaSoundTone(
            id = "notif_amber_tone",
            rawResName = "nexa_snd_notification_miraclei_11l_phone_notification_d_1749143846346_355563",
            rawResId = R.raw.nexa_snd_notification_miraclei_11l_phone_notification_d_1749143846346_355563,
            displayName = "Amber Tone",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Warm phone chime"
        ),
        NexaSoundTone(
            id = "notif_clean_confirm",
            rawResName = "nexa_snd_notification_mixkit_confirmation_tone_2867",
            rawResId = R.raw.nexa_snd_notification_mixkit_confirmation_tone_2867,
            displayName = "Clean Confirm",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Balanced UI confirm chime"
        ),
        NexaSoundTone(
            id = "notif_golden_reward",
            rawResName = "nexa_snd_notification_mixkit_correct_answer_reward_952",
            rawResId = R.raw.nexa_snd_notification_mixkit_correct_answer_reward_952,
            displayName = "Golden Reward",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Uplifting celebratory chime"
        ),
        NexaSoundTone(
            id = "notif_soft_doorbell",
            rawResName = "nexa_snd_notification_mixkit_doorbell_tone_2864",
            rawResId = R.raw.nexa_snd_notification_mixkit_doorbell_tone_2864,
            displayName = "Soft Doorbell",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Two-tone resonant doorbell"
        ),
        NexaSoundTone(
            id = "notif_magic_marimba",
            rawResName = "nexa_snd_notification_mixkit_magic_marimba_2820",
            rawResId = R.raw.nexa_snd_notification_mixkit_magic_marimba_2820,
            displayName = "Magic Marimba",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Woodwind marimba motif"
        ),
        NexaSoundTone(
            id = "notif_astral_halo",
            rawResName = "nexa_snd_notification_mixkit_magic_notification_ring_2344",
            rawResId = R.raw.nexa_snd_notification_mixkit_magic_notification_ring_2344,
            displayName = "Astral Halo",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Sparkling shimmer chime"
        ),
        NexaSoundTone(
            id = "notif_aurora_reveal",
            rawResName = "nexa_snd_notification_mixkit_musical_reveal_961",
            rawResId = R.raw.nexa_snd_notification_mixkit_musical_reveal_961,
            displayName = "Aurora Reveal",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Harmonic reveal flourish"
        ),
        NexaSoundTone(
            id = "notif_studio_signal",
            rawResName = "nexa_snd_notification_universfield_incoming_phone_call_152490",
            rawResId = R.raw.nexa_snd_notification_universfield_incoming_phone_call_152490,
            displayName = "Studio Signal",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Clear stereo pulse alert"
        ),
        NexaSoundTone(
            id = "notif_dewdrop_ping",
            rawResName = "nexa_snd_notification_universfield_new_notification_027_383749",
            rawResId = R.raw.nexa_snd_notification_universfield_new_notification_027_383749,
            displayName = "Dewdrop Ping",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Delicate bright tap"
        ),
        NexaSoundTone(
            id = "notif_echo_spark",
            rawResName = "nexa_snd_notification_universfield_new_notification_051_494246",
            rawResId = R.raw.nexa_snd_notification_universfield_new_notification_051_494246,
            displayName = "Echo Spark",
            group = SoundCatalogGroup.NOTIFICATIONS,
            subtitle = "Resonant double echo"
        ),

        // --- VIBRATION / HAPTIC CUE (1) ---
        NexaSoundTone(
            id = "general_haptic_thud",
            rawResName = "nexa_snd_general_vibration_notify",
            rawResId = R.raw.nexa_snd_general_vibration_notify,
            displayName = "Haptic Thud",
            group = SoundCatalogGroup.VIBRATION,
            subtitle = "Subtle tactile vibration audio cue"
        )
    )

    private val byResName: Map<String, NexaSoundTone> = allTones.associateBy { it.rawResName }
    private val byResId: Map<Int, NexaSoundTone> = allTones.associateBy { it.rawResId }

    val vibrationCueTone: NexaSoundTone = allTones.first { it.rawResName == "nexa_snd_general_vibration_notify" }

    val generalNotificationTones: List<NexaSoundTone> =
        allTones.filter {
            it.group == SoundCatalogGroup.NOTIFICATIONS ||
                it.group == SoundCatalogGroup.CHIMES ||
                it.group == SoundCatalogGroup.VIBRATION
        }

    fun findByResName(resName: String?): NexaSoundTone? {
        if (resName.isNullOrBlank()) return null
        return byResName[resName]
    }

    fun findByResId(@RawRes resId: Int): NexaSoundTone? {
        if (resId == 0) return null
        return byResId[resId]
    }

    fun tonesForCategory(category: SoundCategory): List<NexaSoundTone> {
        val primary = when (category) {
            SoundCategory.MESSAGE,
            SoundCategory.GROUP_MESSAGE -> allTones.filter { it.group == SoundCatalogGroup.MESSAGES }
            SoundCategory.CALL_RINGTONE -> allTones.filter { it.group == SoundCatalogGroup.CALLS }
            SoundCategory.CONNECTION_REQUEST -> allTones.filter { it.group == SoundCatalogGroup.CONNECTION_REQUESTS }
            SoundCategory.TRANSFER_STARTED,
            SoundCategory.TRANSFER_COMPLETED,
            SoundCategory.TRANSFER_FAILED -> allTones.filter { it.group == SoundCatalogGroup.FILE_TRANSFERS }
            SoundCategory.NEARBY_DEVICE,
            SoundCategory.MESH_MESSAGE,
            SoundCategory.MESH_TRANSFER_COMPLETED -> allTones.filter {
                it.group == SoundCatalogGroup.NEARBY_MESH || it.group == SoundCatalogGroup.CHIMES
            }
            SoundCategory.NEW_STATUS,
            SoundCategory.STATUS_INTERACTION -> allTones.filter { it.group == SoundCatalogGroup.STATUS }
        }
        val extra = when (category) {
            SoundCategory.CALL_RINGTONE -> emptyList()
            else -> allTones.filter { it.group == SoundCatalogGroup.NOTIFICATIONS || it.group == SoundCatalogGroup.CHIMES }
        }
        return (primary + extra).distinctBy { it.id }
    }

    fun recommendedDefaultTone(category: SoundCategory): NexaSoundTone {
        return when (category) {
            SoundCategory.MESSAGE -> allTones.first { it.id == "msg_crystal_bell" }
            SoundCategory.GROUP_MESSAGE -> allTones.first { it.id == "msg_glass_whisper" }
            SoundCategory.CALL_RINGTONE -> allTones.first { it.id == "calls_aurora_ring" }
            SoundCategory.CONNECTION_REQUEST -> allTones.first { it.id == "conn_handshake_spark" }
            SoundCategory.TRANSFER_STARTED -> allTones.first { it.id == "xfer_transfer_lift" }
            SoundCategory.TRANSFER_COMPLETED -> allTones.first { it.id == "xfer_bright_complete" }
            SoundCategory.TRANSFER_FAILED -> allTones.first { it.id == "xfer_shield_alert" }
            SoundCategory.NEARBY_DEVICE -> allTones.first { it.id == "mesh_radar" }
            SoundCategory.MESH_MESSAGE -> allTones.first { it.id == "chime_silver_bell" }
            SoundCategory.MESH_TRANSFER_COMPLETED -> allTones.first { it.id == "chime_vault_unlock" }
            SoundCategory.NEW_STATUS -> allTones.first { it.id == "status_story_ripple" }
            SoundCategory.STATUS_INTERACTION -> allTones.first { it.id == "status_pure_sparkle" }
        }
    }
}
