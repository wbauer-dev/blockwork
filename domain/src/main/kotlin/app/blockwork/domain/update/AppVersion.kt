package app.blockwork.domain.update

/**
 * A release version major.minor.patch, as in the git tags (v1.2.3) and the release versionName (1.2.3).
 * Anything after the patch number ("-dev", "-debug") is ignored.
 */
data class AppVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<AppVersion> {

    override fun compareTo(other: AppVersion): Int =
        compareValuesBy(this, other, AppVersion::major, AppVersion::minor, AppVersion::patch)

    override fun toString() = "$major.$minor.$patch"

    companion object {
        private val PATTERN = Regex("""^v?(\d{1,4})\.(\d{1,4})\.(\d{1,4})(?:[-+].*)?$""")

        /** null if [text] is not a version like "1.2.3", "v1.2.3" or "1.2.3-debug". */
        fun parse(text: String): AppVersion? {
            val m = PATTERN.matchEntire(text.trim()) ?: return null
            val (major, minor, patch) = m.destructured
            return AppVersion(major.toInt(), minor.toInt(), patch.toInt())
        }

        /**
         * true if the release [latestTag] is newer than the installed [installedName]. A development
         * build ("0.0.0-dev") counts as older than every release; an unreadable tag is never newer.
         */
        fun isUpdate(installedName: String, latestTag: String): Boolean {
            val latest = parse(latestTag) ?: return false
            val installed = parse(installedName) ?: return true
            return latest > installed
        }
    }
}
