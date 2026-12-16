package eu.kanade.tachiyomi.data.remoteftp

import org.apache.commons.net.ftp.FTPReply
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class FtpAbortHandlingTest {
    @Test
    fun `accepts server positive completion after transfer abort`() {
        assertTrue(ftpAbortCompleted(426, 200))
        assertTrue(ftpAbortCompleted(426, 226))
    }

    @Test
    fun `accepts direct positive abort reply`() {
        assertTrue(ftpAbortCompleted(225))
        assertTrue(ftpAbortCompleted(226))
    }

    @Test
    fun `rejects incomplete or failed abort exchange`() {
        assertFalse(ftpAbortCompleted(426))
        assertFalse(ftpAbortCompleted(426, FTPReply.COMMAND_NOT_IMPLEMENTED))
        assertFalse(ftpAbortCompleted(FTPReply.FILE_ACTION_NOT_TAKEN, 200))
    }
}
