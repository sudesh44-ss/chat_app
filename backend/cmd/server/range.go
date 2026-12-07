package main

import (
	"strconv"
	"strings"
)

// parseByteRange parses a single-range "bytes=start-end" request header.
// It returns partial=false when the header is absent, multi-range, or unsatisfiable
// (in which case the caller serves the whole blob).
func parseByteRange(header string, size int64) (start int64, end int64, partial bool) {
	if header == "" || size <= 0 || !strings.HasPrefix(header, "bytes=") {
		return 0, size - 1, false
	}
	spec := strings.TrimSpace(strings.TrimPrefix(header, "bytes="))
	if spec == "" || strings.Contains(spec, ",") {
		return 0, size - 1, false
	}
	parts := strings.SplitN(spec, "-", 2)
	if len(parts) != 2 {
		return 0, size - 1, false
	}
	startStr := strings.TrimSpace(parts[0])
	endStr := strings.TrimSpace(parts[1])

	if startStr == "" {
		// Suffix range: the final N bytes.
		n, err := strconv.ParseInt(endStr, 10, 64)
		if err != nil || n <= 0 {
			return 0, size - 1, false
		}
		if n > size {
			n = size
		}
		return size - n, size - 1, true
	}

	s, err := strconv.ParseInt(startStr, 10, 64)
	if err != nil || s < 0 || s >= size {
		return 0, size - 1, false
	}
	start = s
	end = size - 1
	if endStr != "" {
		e, err := strconv.ParseInt(endStr, 10, 64)
		if err != nil || e < s {
			return 0, size - 1, false
		}
		if e < end {
			end = e
		}
	}
	return start, end, true
}
