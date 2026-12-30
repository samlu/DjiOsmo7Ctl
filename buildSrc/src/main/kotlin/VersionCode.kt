/**
 * Derives and strictly validates an Android integer versionCode from a semantic versionName.
 *
 * Format: `X.Y.Z` or `X.Y.Z-betaNN` (no `v` prefix, no other suffixes, exactly two digits for NN).
 * - major in 0..20
 * - minor in 0..999
 * - patch in 0..999
 * - stage = 99 (stable) or NN in 01..98 (`-beta00` and `-beta99` rejected)
 *
 * Formula: `major * 100_000_000 + minor * 100_000 + patch * 100 + stage`
 * Asserted <= 2_100_000_000 (Google Play limit).
 */
fun computeAndValidateVersionCode(version: String): Int {
    val regex = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-beta(\d{2}))?$""")
    val match = regex.matchEntire(version)
        ?: throw IllegalArgumentException(
            "[VersionCode Error] Malformed versionName: '$version'. " +
                "Must follow 'X.Y.Z' or 'X.Y.Z-betaNN' format (no 'v' prefix, two-digit beta)."
        )

    val major = match.groupValues[1].toLong()
    val minor = match.groupValues[2].toLong()
    val patch = match.groupValues[3].toLong()
    val betaStr = match.groupValues[4]

    require(major in 0L..20L) {
        "[VersionCode Error] Major version ($major) in '$version' must be in 0..20."
    }
    require(minor in 0L..999L) {
        "[VersionCode Error] Minor version ($minor) in '$version' must be in 0..999."
    }
    require(patch in 0L..999L) {
        "[VersionCode Error] Patch version ($patch) in '$version' must be in 0..999."
    }

    val stage = if (betaStr.isEmpty()) {
        99L
    } else {
        val num = betaStr.toLong()
        require(num in 1L..98L) {
            "[VersionCode Error] Beta number ($betaStr) in '$version' must be in 01..98."
        }
        num
    }

    val computed = major * 100_000_000L + minor * 100_000L + patch * 100L + stage
    require(computed in 1L..2_100_000_000L) {
        "[VersionCode Error] Computed versionCode ($computed) for '$version' exceeds Play limit 2_100_000_000."
    }
    return computed.toInt()
}
