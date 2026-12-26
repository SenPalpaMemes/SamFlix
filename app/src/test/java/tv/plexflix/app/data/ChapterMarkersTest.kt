package tv.plexflix.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterMarkersTest {
    @Test fun namedChapters_becomeIntroAndCredits() {
        val m = chapterMarkers(
            listOf(
                Triple(0L, 0L, "Recap"), Triple(60_000L, 0L, "Opening"), Triple(150_000L, 0L, "Part A"),
                Triple(1_200_000L, 0L, "End Credits"),
            ),
            1_320_000L,
        )
        assertEquals(listOf(PlexMarker("intro", 60_000, 150_000), PlexMarker("credits", 1_200_000, 1_320_000)), m)
    }

    @Test fun usesEndTimes_andIgnoresOtherNames() {
        val m = chapterMarkers(listOf(Triple(0L, 90_000L, "Intro"), Triple(90_000L, 0L, "Chapter 2"), Triple(500_000L, 0L, "The Credits Scene")), 600_000)
        assertEquals(listOf(PlexMarker("intro", 0, 90_000)), m)
    }

    @Test fun tooShort_ignored() =
        assertEquals(emptyList<PlexMarker>(), chapterMarkers(listOf(Triple(0L, 2_000L, "Intro")), 600_000))
}
