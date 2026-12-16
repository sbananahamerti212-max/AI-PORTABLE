package eu.kanade.tachiyomi.data.custom

import eu.kanade.tachiyomi.data.remoteftp.FtpCredentialStore
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.model.StubSource
import java.io.File

class DownloadDestinationResolverTest {

    @Test
    fun `global extension folder maps back to itself for the same extension`() {
        val destination = DownloadDestinationResolver.globalDestination(
            globalPath = "/storage/emulated/0/Mihon/downloads/MangaFlix (PT-BR)",
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Exemplo",
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Mihon/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            destination,
        )
    }

    @Test
    fun `global extension folder puts other extensions as siblings`() {
        val destination = DownloadDestinationResolver.globalDestination(
            globalPath = "/storage/emulated/0/Mihon/downloads/MangaFlix (PT-BR)",
            sourceDirectory = "Outra Fonte",
            mangaDirectory = "Exemplo",
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Mihon/downloads/Outra Fonte/Exemplo"),
            ),
            destination,
        )
    }

    @Test
    fun `global root keeps downloads extension manga structure`() {
        val destination = DownloadDestinationResolver.globalDestination(
            globalPath = "/storage/emulated/0/Mihon",
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Exemplo",
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Mihon/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            destination,
        )
    }

    @Test
    fun `global ftp extension folder maps back to itself`() {
        val destination = DownloadDestinationResolver.globalDestination(
            globalPath = "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)",
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Exemplo",
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Ftp(
                "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo",
            ),
            destination,
        )
    }

    @Test
    fun `global local root with spaces resolves below downloads extension manga`() {
        val destination = DownloadDestinationResolver.globalDestination(
            globalPath = "/storage/emulated/0/mihon edge2",
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Exemplo",
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/mihon edge2/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            destination,
        )
    }

    @Test
    fun `blank global and no legacy ftp is default local never ftp`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Default,
            resolveDestination(globalPath = "", legacyFtpUrl = ""),
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Default,
            resolveDestination(globalPath = "  ", legacyFtpUrl = "  "),
        )
    }

    @Test
    fun `explicit legacy ftp url is used only when global is blank`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Ftp(
                "ftp://host:21/base/downloads/MangaFlix%20(PT-BR)/Exemplo",
            ),
            resolveDestination(globalPath = "", legacyFtpUrl = "ftp://host:21/base"),
        )
    }

    @Test
    fun `global local wins over a leftover legacy ftp url`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/mihon edge2/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            resolveDestination(
                globalPath = "/storage/emulated/0/mihon edge2",
                legacyFtpUrl = "ftp://host:21/base",
            ),
        )
    }

    @Test
    fun `global ftp wins over a leftover legacy ftp url`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Ftp(
                "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)/Exemplo",
            ),
            resolveDestination(
                globalPath = "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)",
                legacyFtpUrl = "ftp://other:21/base",
            ),
        )
    }

    @Test
    fun `per manga override wins over global and legacy`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Local(File("/storage/emulated/0/override")),
            DownloadDestinationResolver.resolveDestination(
                override = "/storage/emulated/0/override",
                globalPath = "/storage/emulated/0/mihon edge2",
                legacyFtpUrl = "ftp://host:21/base",
                sourceDirectory = "MangaFlix (PT-BR)",
                mangaDirectory = "Exemplo",
            ),
        )
    }

    @Test
    fun `invalid legacy value falls back to default instead of ftp`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Default,
            resolveDestination(globalPath = "", legacyFtpUrl = "/storage/emulated/0/mihon"),
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Default,
            resolveDestination(globalPath = "", legacyFtpUrl = "ftp://"),
        )
    }

    @Test
    fun `saving global local clears legacy ftp and resolving stays local`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.ftpDownloadDestinationUrl.set("ftp://host:21/base")

        assertTrue(resolver.configureGlobal("/storage/emulated/0/mihon edge2"))

        assertEquals("/storage/emulated/0/mihon edge2", preferences.libraryGlobalPath.get())
        assertEquals("", preferences.ftpDownloadDestinationUrl.get())
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/mihon edge2/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            resolver.resolve(
                Manga.create().copy(title = "Exemplo"),
                StubSource(id = 1L, language = "pt-br", name = "MangaFlix"),
            ),
        )
    }

    @Test
    fun `saving global ftp clears legacy ftp`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.ftpDownloadDestinationUrl.set("ftp://host:21/base")

        assertTrue(resolver.configureGlobal("ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)"))

        assertEquals(
            "ftp://host:21/mihon/downloads/MangaFlix%20(PT-BR)",
            preferences.libraryGlobalPath.get(),
        )
        assertEquals("", preferences.ftpDownloadDestinationUrl.get())
    }

    @Test
    fun `saving legacy ftp clears global local`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.libraryGlobalPath.set("/storage/emulated/0/mihon edge2")

        assertTrue(resolver.configureFtpDestination("ftp://host:21/base"))

        assertEquals("ftp://host:21/base", preferences.ftpDownloadDestinationUrl.get())
        assertEquals("", preferences.libraryGlobalPath.get())
    }

    @Test
    fun `invalid destination leaves both preferences untouched`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.libraryGlobalPath.set("/storage/emulated/0/mihon edge2")
        preferences.ftpDownloadDestinationUrl.set("ftp://host:21/base")

        assertFalse(resolver.configureGlobal("relative/path"))
        assertFalse(resolver.configureFtpDestination("/storage/emulated/0/mihon"))
        assertFalse(resolver.configureFtpDestination("ftp://"))

        assertEquals("/storage/emulated/0/mihon edge2", preferences.libraryGlobalPath.get())
        assertEquals("ftp://host:21/base", preferences.ftpDownloadDestinationUrl.get())
    }

    @Test
    fun `resolving with a corrupt legacy value is default and clears it`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.ftpDownloadDestinationUrl.set("ftp://")

        val destination = resolver.resolve(
            Manga.create().copy(title = "Exemplo"),
            StubSource(id = 1L, language = "pt-br", name = "MangaFlix"),
        )

        assertEquals(DownloadDestinationResolver.Destination.Default, destination)
        assertEquals("", preferences.ftpDownloadDestinationUrl.get())
    }

    @Test
    fun `clearing one destination does not clear the other`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        val resolver = resolver(preferences)
        preferences.libraryGlobalPath.set("/storage/emulated/0/mihon edge2")
        preferences.ftpDownloadDestinationUrl.set("ftp://host:21/base")

        assertTrue(resolver.configureGlobal(""))
        assertEquals("", preferences.libraryGlobalPath.get())
        assertEquals("ftp://host:21/base", preferences.ftpDownloadDestinationUrl.get())

        preferences.libraryGlobalPath.set("/storage/emulated/0/mihon edge2")
        assertTrue(resolver.configureFtpDestination(""))
        assertEquals("", preferences.ftpDownloadDestinationUrl.get())
        assertEquals("/storage/emulated/0/mihon edge2", preferences.libraryGlobalPath.get())
    }

    @Test
    fun `global extension folder outside downloads maps back to itself`() {
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Backup/MangaFlix (PT-BR)/Exemplo"),
            ),
            DownloadDestinationResolver.globalDestination(
                globalPath = "/storage/emulated/0/Backup/MangaFlix (PT-BR)",
                sourceDirectory = "MangaFlix (PT-BR)",
                mangaDirectory = "Exemplo",
            ),
        )
        assertEquals(
            DownloadDestinationResolver.Destination.Ftp(
                "ftp://host:21/backup/MangaFlix%20(PT-BR)/Exemplo",
            ),
            DownloadDestinationResolver.globalDestination(
                globalPath = "ftp://host:21/backup/MangaFlix%20(PT-BR)",
                sourceDirectory = "MangaFlix (PT-BR)",
                mangaDirectory = "Exemplo",
            ),
        )
        // Another extension still gets the downloads structure below the root.
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Backup/MangaFlix (PT-BR)/downloads/Outra Fonte/Exemplo"),
            ),
            DownloadDestinationResolver.globalDestination(
                globalPath = "/storage/emulated/0/Backup/MangaFlix (PT-BR)",
                sourceDirectory = "Outra Fonte",
                mangaDirectory = "Exemplo",
            ),
        )
    }

    @Test
    fun `saved local path not in use falls back to global and stays saved`() {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        preferences.libraryGlobalPath.set("/storage/emulated/0/Backup mangás")
        val resolver = resolver(preferences)
        val source = StubSource(id = 1L, language = "pt-br", name = "MangaFlix")
        val manga = Manga.create().copy(
            title = "Exemplo",
            memo = DownloadDestinationResolver.memoWithPathChoice(
                buildJsonObject { put("other", JsonPrimitive("kept")) },
                savedPath = "/storage/emulated/0/pasta local",
                useSavedPath = false,
            ),
        )

        assertEquals("/storage/emulated/0/pasta local", resolver.savedOverrideValue(manga))
        assertEquals(null, resolver.overrideValue(manga))
        assertFalse(resolver.pathChoice(manga).isLocalActive)
        assertEquals(
            DownloadDestinationResolver.Destination.Local(
                File("/storage/emulated/0/Backup mangás/downloads/MangaFlix (PT-BR)/Exemplo"),
            ),
            resolver.resolve(manga, source),
        )
        // Turning it back on is the same saved path, now active.
        val inUse = manga.copy(
            memo = DownloadDestinationResolver.memoWithPathChoice(
                manga.memo,
                savedPath = "/storage/emulated/0/pasta local",
                useSavedPath = true,
            ),
        )
        assertEquals("/storage/emulated/0/pasta local", resolver.overrideValue(inUse))
        assertEquals(
            DownloadDestinationResolver.Destination.Local(File("/storage/emulated/0/pasta local")),
            resolver.resolve(inUse, source),
        )
    }

    @Test
    fun `local path saved before the active choice existed stays in use`() {
        val memo = buildJsonObject {
            put(
                DownloadDestinationResolver.OVERRIDE_KEY,
                JsonPrimitive("/storage/emulated/0/pasta local"),
            )
        }
        val choice = DownloadDestinationResolver.pathChoiceFromMemo(memo)
        assertTrue(choice.useSavedPath)
        assertTrue(choice.isLocalActive)
    }

    @Test
    fun `removing the local path clears both keys and keeps other memo`() {
        val memo = DownloadDestinationResolver.memoWithPathChoice(
            buildJsonObject { put("other", JsonPrimitive("kept")) },
            savedPath = "/storage/emulated/0/pasta local",
            useSavedPath = false,
        )
        val removed = DownloadDestinationResolver.memoWithPathChoice(memo, null, false)
        assertEquals(JsonObject(mapOf("other" to JsonPrimitive("kept"))), removed)
        val choice = DownloadDestinationResolver.pathChoiceFromMemo(removed)
        assertEquals(null, choice.savedPath)
        assertFalse(choice.isLocalActive)
    }

    @Test
    fun `setOverride and removeOverride write the choice through the repository`() = runBlocking {
        val preferences = DownloadPreferences(InMemoryPreferenceStore())
        preferences.libraryGlobalPath.set("/storage/emulated/0/Backup mangás")
        val manga = Manga.create().copy(id = 7L, title = "Exemplo")
        var writtenMemo: JsonObject? = null
        val repository = mockk<MangaRepository>()
        coEvery { repository.getMangaById(7L) } returns manga.copy(memo = writtenMemo ?: JsonObject(emptyMap()))
        coEvery { repository.updateRemote(any()) } answers {
            writtenMemo = firstArg<tachiyomi.domain.manga.model.MangaRemoteUpdate>().memo
            true
        }
        val resolver = DownloadDestinationResolver(
            preferences = preferences,
            credentialStore = mockk<FtpCredentialStore>(relaxed = true),
            libraryPreferences = LibraryPreferences(InMemoryPreferenceStore()),
            mangaRepository = repository,
        )

        assertTrue(resolver.setOverride(manga, "/storage/emulated/0/pasta local", useSavedPath = false))
        var choice = DownloadDestinationResolver.pathChoiceFromMemo(writtenMemo!!)
        assertEquals("/storage/emulated/0/pasta local", choice.savedPath)
        assertFalse(choice.useSavedPath)

        assertTrue(resolver.setOverride(manga, "/storage/emulated/0/pasta local", useSavedPath = true))
        choice = DownloadDestinationResolver.pathChoiceFromMemo(writtenMemo!!)
        assertTrue(choice.isLocalActive)

        assertTrue(resolver.removeOverride(manga))
        choice = DownloadDestinationResolver.pathChoiceFromMemo(writtenMemo!!)
        assertEquals(null, choice.savedPath)
        assertFalse(choice.isLocalActive)
    }

    private fun resolveDestination(
        globalPath: String,
        legacyFtpUrl: String,
    ): DownloadDestinationResolver.Destination =
        DownloadDestinationResolver.resolveDestination(
            override = null,
            globalPath = globalPath,
            legacyFtpUrl = legacyFtpUrl,
            sourceDirectory = "MangaFlix (PT-BR)",
            mangaDirectory = "Exemplo",
        )

    private fun resolver(preferences: DownloadPreferences): DownloadDestinationResolver =
        DownloadDestinationResolver(
            preferences = preferences,
            credentialStore = mockk<FtpCredentialStore>(relaxed = true),
            libraryPreferences = LibraryPreferences(InMemoryPreferenceStore()),
            mangaRepository = mockk<MangaRepository>(relaxed = true),
        )
}
