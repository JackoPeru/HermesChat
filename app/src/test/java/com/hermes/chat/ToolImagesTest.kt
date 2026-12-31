package com.hermes.chat

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * "Cosa sta guardando l'agente": il gateway risolve le immagini negli argomenti dei
 * tool (vision_analyze, I2I, images di delegate_task) in URL /v1/media/... e le allega
 * agli eventi tool.* nel campo "images". Il parser le legge e il reducer le mette sulla
 * card tool (canale attachments): la card le disegna e il tap apre il FullImageViewer.
 * Forma lato gateway: api_server._tool_progress → session_api_media.tool_event_images.
 */
class ToolImagesTest {

    private fun ev(json: String) = requireNotNull(parseSseData(json)) { "parseSseData: $json" }

    @Test
    fun `tool started frame parses the images array in order`() {
        val e = ev("""{"event":"tool.started","tool_name":"vision_analyze","run_id":"r1","seq":7,
            "images":["/v1/media/scratch%2Fshot.png","https://example.com/a.png","","  "]}""")
        assertEquals(
            listOf("/v1/media/scratch%2Fshot.png", "https://example.com/a.png"),
            e.images,
        )
    }

    @Test
    fun `tool card gets the images and keeps them after completion`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze",
            "preview":"che c'è?", "run_id":"r1","seq":1,
            "images":["/v1/media/scratch%2Fshot.png"]}"""))
        val card = state.items.last()
        assertEquals("tool", card.role)
        assertEquals(listOf("/v1/media/scratch%2Fshot.png"), card.attachments)
        // tool.completed chiude la fase attiva ma non cancella l'immagine mostrata.
        state = Reducer.apply(state, ev("""{"event":"tool.completed","tool_name":"vision_analyze","run_id":"r1","seq":2}"""))
        assertEquals(listOf("/v1/media/scratch%2Fshot.png"), state.items.last().attachments)
    }

    @Test
    fun `tools without images keep an empty attachment list`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"type":"run.started","run_id":"r1"}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"terminal","run_id":"r1","seq":1}"""))
        assertEquals(emptyList<String>(), state.items.last().attachments)
    }

    @Test
    fun `replayed attached frame does not duplicate the tool card`() {
        // Il replay di /v1/runs/{id}/events riconsegna lo stesso seq: la card con
        // l'immagine resta una sola.
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze","run_id":"r1","seq":4,"images":["/v1/media/x.png"]}"""))
        val first = state.items.size
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze","run_id":"r1","seq":4,"images":["/v1/media/x.png"]}"""))
        assertEquals(first, state.items.size)
        assertEquals(1, state.items.count { it.role == "tool" })
    }

    @Test
    fun `image path in tool args is a fallback when gateway images are absent`() {
        val e = ev("""{"event":"tool.started","tool_name":"vision_analyze",
            "args":{"image_url":"/home/matteo/.hermes/cache/scratch/shot.png","prompt":"che c'è?"}}""")
        assertEquals(listOf("/home/matteo/.hermes/cache/scratch/shot.png"), e.images)
    }

    @Test
    fun `images arriving only on tool completion are kept on the card`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze","run_id":"r1","seq":1}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.completed","tool_name":"vision_analyze","run_id":"r1","seq":2,
            "images":["/v1/media/x.png"]}"""))
        assertEquals(listOf("/v1/media/x.png"), state.items.last().attachments)
        assertEquals("done", state.items.last().state)
    }

    @Test
    fun `parallel calls with the same tool name close by call id`() {
        var state = ChatUiState()
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze","tool_call_id":"call-a","run_id":"r1","seq":1,"images":["/v1/media/a.png"]}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.started","tool_name":"vision_analyze","tool_call_id":"call-b","run_id":"r1","seq":2,"images":["/v1/media/b.png"]}"""))
        state = Reducer.apply(state, ev("""{"event":"tool.completed","tool_name":"vision_analyze","tool_call_id":"call-a","run_id":"r1","seq":3}"""))
        var rows = state.items.filter { it.role == "tool" }
        assertEquals("done", rows[0].state)
        assertEquals("streaming", rows[1].state)
        assertEquals(listOf("/v1/media/a.png"), rows[0].attachments)
        assertEquals(listOf("/v1/media/b.png"), rows[1].attachments)
        state = Reducer.apply(state, ev("""{"event":"tool.completed","tool_name":"vision_analyze","tool_call_id":"call-b","run_id":"r1","seq":4}"""))
        rows = state.items.filter { it.role == "tool" }
        assertEquals("done", rows[1].state)
        assertEquals(listOf("/v1/media/b.png"), rows[1].attachments)
    }
}
