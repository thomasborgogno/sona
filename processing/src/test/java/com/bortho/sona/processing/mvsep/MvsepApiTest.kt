package com.bortho.sona.processing.mvsep

import com.bortho.sona.domain.Stem
import com.bortho.sona.domain.StemLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MvsepApiTest {
    // Trimmed from a real `separation/get` response of a public sep_type 101 job (peaks removed).
    private val doneLeadRhythm = """
        {"success":true,"status":"done","data":{"hash":"20261213112013-2e6f01469e-x.mp3",
         "algorithm":"MVSep Lead/Rhythm Guitar (lead-guitar, rhythm-guitar)","output_format":"flac (lossless, 16 bit)",
         "files":[
          {"type":"All guitar","url":"https://de2.mvsep.com/storage/processed/2e/x_lrg_mt_0_all-guitar.flac","size":"8.80 MB","bytes":9227537,"image":null,"download":"x_lrg_mt_0_all-guitar.flac"},
          {"type":"No guitar","url":"https://de2.mvsep.com/storage/processed/2e/x_lrg_mt_0_no-guitar.flac","size":"8.80 MB","bytes":9227537,"image":null,"download":"x_lrg_mt_0_no-guitar.flac"},
          {"type":"Lead guitar","url":"https://de2.mvsep.com/storage/processed/2e/x_lrg_mt_0_lead-guitar.flac","size":"8.80 MB","bytes":9227537,"image":null,"download":"x_lrg_mt_0_lead-guitar.flac"},
          {"type":"Rhythm guitar","url":"https://de2.mvsep.com/storage/processed/2e/x_lrg_mt_0_rhythm-guitar.flac","size":"8.80 MB","bytes":9227537,"image":null,"download":"x_lrg_mt_0_rhythm-guitar.flac"}
         ],"date":"2026-12-13 11:20:13"}}
    """.trimIndent()

    // Trimmed from a real sep_type 31 job.
    private val doneGuitar = """
        {"success":true,"status":"done","data":{"files":[
          {"type":"Guitar","url":"https://de2.mvsep.com/storage/processed/ab/20261214011423-ab6154abf3-rockixe-mp3-160k-1_guitar-model_mt_7_guitar.mp3","bytes":9038410,"download":"rockixe-mp3-160k-1_guitar-model_mt_7_guitar.mp3"},
          {"type":"Other","url":"https://de2.mvsep.com/storage/processed/ab/20261214011423-ab6154abf3-rockixe-mp3-160k-1_guitar-model_mt_7_other.mp3","bytes":9038410,"download":"rockixe-mp3-160k-1_guitar-model_mt_7_other.mp3"}
        ]}}
    """.trimIndent()

    @Test
    fun parsesDoneAndSelectsLeadRhythm() {
        val st = MvsepApi.parseStatus(doneLeadRhythm)
        assertTrue(st is MvsepApi.Status.Done)
        val files = (st as MvsepApi.Status.Done).files
        assertEquals(listOf("all-guitar", "no-guitar", "lead-guitar", "rhythm-guitar"), files.map { it.key })
        val (sel, missing) = MvsepApi.selectFiles(files, StemLayout.LEAD_RHYTHM)
        assertTrue(missing.isEmpty())
        assertTrue(sel.getValue(Stem.LEAD).url.endsWith("_lead-guitar.flac"))
        assertTrue(sel.getValue(Stem.RHYTHM).url.endsWith("_rhythm-guitar.flac"))
        // The single-guitar key must not match "all-guitar"/"lead-guitar".
        assertEquals(listOf("guitar"), MvsepApi.selectFiles(files, StemLayout.SINGLE_GUITAR).second)
    }

    @Test
    fun selectsGuitar() {
        val files = (MvsepApi.parseStatus(doneGuitar) as MvsepApi.Status.Done).files
        val (sel, missing) = MvsepApi.selectFiles(files, StemLayout.SINGLE_GUITAR)
        assertTrue(missing.isEmpty())
        assertEquals(9038410L, sel.getValue(Stem.GUITAR).bytes)
        assertTrue(sel.getValue(Stem.GUITAR).url.endsWith("_guitar.mp3"))
    }

    @Test
    fun keyFallsBackToTypeLabel() {
        val f = MvsepApi.OutputFile(type = "Rhythm guitar", url = "https://x/abc", download = null, bytes = null)
        assertEquals("rhythm-guitar", f.key)
    }

    @Test
    fun parsesOtherStatuses() {
        assertEquals(MvsepApi.Status.Waiting(3, 2),
            MvsepApi.parseStatus("""{"success":true,"status":"waiting","data":{"queue_count":3,"current_order":2}}"""))
        assertEquals(MvsepApi.Status.Processing, MvsepApi.parseStatus("""{"success":true,"status":"processing","data":{"message":"x"}}"""))
        assertEquals(MvsepApi.Status.Distributing(1, 4),
            MvsepApi.parseStatus("""{"success":true,"status":"distributing","data":{"finished_chunks":"1","all_chunks":4}}"""))
        assertEquals(MvsepApi.Status.Merging, MvsepApi.parseStatus("""{"success":true,"status":"merging","data":{}}"""))
        assertEquals(MvsepApi.Status.Failed("Bad file"), MvsepApi.parseStatus("""{"success":true,"status":"failed","data":{"message":"Bad file"}}"""))
        assertEquals(MvsepApi.Status.NotFound,
            MvsepApi.parseStatus("""{"success":false,"status":"not_found","data":{"message":"File or File Hash not found"}}"""))
        assertTrue(MvsepApi.parseStatus("<html>oops</html>") is MvsepApi.Status.Unknown)
    }

    @Test
    fun parsesCreate() {
        assertEquals(MvsepApi.CreateResult.Created("20240119124024-413c481b80-10-a.mp3"),
            MvsepApi.parseCreate("""{"success":true,"data":{"link":"https://mvsep.com/api/separation/get?hash=h","hash":"20240119124024-413c481b80-10-a.mp3"}}"""))
        assertEquals(MvsepApi.CreateResult.Failed("Invalid api token"),
            MvsepApi.parseCreate("""{"success":false,"data":{"message":"Invalid api token"}}"""))
        assertEquals(MvsepApi.CreateResult.Failed(null), MvsepApi.parseCreate("not json"))
    }

    @Test
    fun modelsAndKeys() {
        assertEquals(MvsepApi.Model(31, 7), MvsepApi.modelFor(StemLayout.SINGLE_GUITAR))
        assertEquals(MvsepApi.Model(101, 0), MvsepApi.modelFor(StemLayout.LEAD_RHYTHM))
    }
}
