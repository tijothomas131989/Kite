package app.kite.probe.domain.model

/** The three shelves of the Files page (D86). */
enum class FileGroup(val title: String) {
    PAPERS("Car papers"),
    HEALTH("Health reports"),
    RECORDINGS("Recordings"),
}

/**
 * What a file is. [words] are what people type to find it ("dl", "pcc", "policy"),
 * in lower case. [slug] is stored in the index and must never change.
 */
enum class FileCategory(val slug: String, val label: String, val group: FileGroup, val words: List<String>) {
    RC("rc", "RC book", FileGroup.PAPERS, listOf("rc", "registration", "registration certificate", "rc book", "smart card")),
    LICENCE("licence", "Driving licence", FileGroup.PAPERS, listOf("licence", "license", "dl", "driving", "driver")),
    INSURANCE("insurance", "Insurance", FileGroup.PAPERS, listOf("insurance", "policy", "cover", "claim")),
    PUC("puc", "Pollution (PUC)", FileGroup.PAPERS, listOf("puc", "pcc", "pollution", "emission", "smoke")),
    FASTAG("fastag", "FASTag", FileGroup.PAPERS, listOf("fastag", "toll", "kyc")),
    SERVICE("service", "Service records", FileGroup.PAPERS, listOf("service", "invoice", "workshop", "bill", "repair", "warranty")),
    OTHER("other", "Other papers", FileGroup.PAPERS, listOf("other", "document", "paper", "permit", "loan")),
    HEALTH("health", "Health report", FileGroup.HEALTH, listOf("health", "report", "fault", "obd", "scan", "check")),
    RECORDING("recording", "Camera recording", FileGroup.RECORDINGS, listOf("recording", "video", "camera", "dashcam", "photo", "still")),
    FOOTAGE("footage", "360° footage", FileGroup.RECORDINGS, listOf("360", "footage", "quad", "surround", "reality")),
    ;

    companion object {
        fun ofSlug(slug: String?): FileCategory = entries.firstOrNull { it.slug == slug } ?: OTHER
        fun of(group: FileGroup): List<FileCategory> = entries.filter { it.group == group }
    }
}

enum class FileKind(val label: String) { PDF("PDF"), IMAGE("Photo"), VIDEO("Video"), TEXT("Text"), OTHER("File") }

/**
 * One file on the Files page. [path] is relative to the app's private files folder.
 * [found] files were made by Kite itself (camera recordings, stills): they are listed from
 * where they are, not copied, and cannot be moved to another shelf.
 */
data class FileEntry(
    val id: String,
    val name: String,
    val category: FileCategory,
    val kind: FileKind,
    val bytes: Long,
    val addedMs: Long,
    val path: String,
    val found: Boolean = false,
)
