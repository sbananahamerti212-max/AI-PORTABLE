package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BackupMangaCoverTest {

    @Test
    fun roundTripsCustomCoverBytesAsAnOptionalExtensionField() {
        val cover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0xFF.toByte())
        val original = BackupManga(source = 0L, url = "/manga", customCover = cover)

        val encoded = ProtoBuf.encodeToByteArray(BackupManga.serializer(), original)
        val restored = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), encoded)

        assertArrayEquals(cover, restored.customCover)
    }

    @Test
    fun olderBackupEntryWithoutCoverUsesNullDefault() {
        val original = BackupManga(source = 0L, url = "/manga")

        val encoded = ProtoBuf.encodeToByteArray(BackupManga.serializer(), original)
        val restored = ProtoBuf.decodeFromByteArray(BackupManga.serializer(), encoded)

        assertNull(restored.customCover)
    }
}
