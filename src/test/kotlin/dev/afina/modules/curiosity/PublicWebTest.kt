package dev.afina.modules.curiosity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicWebTest {
    @Test fun parsesOpenAlexWorksWithDatesLinksAuthorsAndAbstract() {
        val body = """
            {"results":[
              {"id":"https://openalex.org/W1","doi":"https://doi.org/10.1000/abc","display_name":"Birdsong learning study",
               "publication_date":"2020-05-17","publication_year":2020,"cited_by_count":12,"is_retracted":false,
               "authorships":[{"author":{"display_name":"A. One"}},{"author":{"display_name":"B. Two"}}],
               "primary_location":{"landing_page_url":"https://journal.example/w1"},
               "abstract_inverted_index":{"Birds":[0],"learn":[1],"song":[2]}},
              {"id":"https://openalex.org/W2","display_name":"No DOI item","publication_year":2019,"primary_location":{}}
            ]}
        """.trimIndent()
        val works = PublicWeb.parseOpenAlexWorks(body)
        assertEquals(2, works.size)
        val w = works[0]
        assertEquals("Birdsong learning study", w.title)
        assertEquals("https://doi.org/10.1000/abc", w.url)
        assertEquals("10.1000/abc", w.doi)
        assertEquals("2020-05-17", w.publishedLabel)
        assertTrue(w.publishedAt > 0)
        assertEquals("A. One, B. Two", w.authors)
        assertEquals("Birds learn song", w.abstractText)
        assertEquals(12, w.citedBy)
        assertEquals(64, w.recordSha256.length)
        assertEquals("https://openalex.org/W2", works[1].url)
        assertTrue(works[1].publishedAt > 0)
    }

    @Test fun parsesWikipediaSearchAndEncodesLinks() {
        val body = """
            {"query":{"search":[
              {"title":"Bird vocalization","snippet":"<span class=\"searchmatch\">Birdsong</span> is learned","timestamp":"2024-01-02T03:04:05Z"},
              {"title":"Zebra finch","snippet":"A songbird","timestamp":"2023-02-03T00:00:00Z"}
            ]}}
        """.trimIndent()
        val hits = PublicWeb.parseWikiSearch(body, "en")
        assertEquals(2, hits.size)
        assertEquals("Bird vocalization", hits[0].title)
        assertEquals("https://en.wikipedia.org/wiki/Bird_vocalization", hits[0].url)
        assertFalse(hits[0].snippet.contains("<span"))
        assertTrue(hits[0].timestampMs > 0)
    }

    @Test fun blocksPrivateAndNonHttpsPublicLookupUrls() {
        assertFalse(PublicWeb.isAllowedPublicUrl("http://api.openalex.org/works"))
        assertFalse(PublicWeb.isAllowedPublicUrl("https://127.0.0.1/health"))
        assertFalse(PublicWeb.isAllowedPublicUrl("https://localhost/x"))
        assertFalse(PublicWeb.isAllowedPublicUrl("https://192.168.31.231/x"))
        assertFalse(PublicWeb.isAllowedPublicUrl("file:///etc/passwd"))
        // Literal public IPs avoid making the isolated offline build depend on DNS.
        assertTrue(PublicWeb.isAllowedPublicUrl("https://1.1.1.1/works?search=birds"))
        assertTrue(PublicWeb.isAllowedPublicUrl("https://8.8.8.8/wiki"))
    }
}
