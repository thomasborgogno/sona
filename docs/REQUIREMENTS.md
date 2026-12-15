# Sona: requisiti (v0.1, 2026-12-14)

App Android (telefono e tablet) per studiare il repertorio di chitarra delle proprie band partendo dalle registrazioni dei live.
Uso personale, singolo utente. Offline-first.

## 1. Band e scaletta
- Più band; ogni band ha una scaletta ordinabile (drag & drop) di brani, rinominabili.
- Impostazioni band:
  - modalità chitarre: **una chitarra** (1 stem) oppure **due chitarre** (stem solista + stem ritmica);
  - nome dell'altro chitarrista (usato nei nomi dei ruoli);
  - pausa di default tra i brani (configurabile).
- **Durata stimata dello show** = somma delle durate dei brani + pause (di default o personalizzate).

## 2. Brano
- Sorgente: registrazione stereo del live (import da file).
- Tracce aggiuntive opzionali: **click** e **counter** (le tracce in-ear).
  - Restano separate, con volume e mute indipendenti.
  - Click e counter sono già allineati tra loro: **un unico offset** li sposta insieme rispetto al live (nudge fine in ms), con **suggerimento automatico** (cross-correlazione click ↔ batteria del live).
- Velocità (time-stretch) e intonazione (pitch-shift, in semitoni/cent) **per brano**. Nessun pitch shift globale.
- Nota di transizione (testo libero: cambio chitarra, accordatura, patch…) e **pausa personalizzata dopo il brano** (sovrascrive quella di default).

## 3. Analisi automatica (correggibile)
- **Mappa del tempo** (beat e downbeat), non un BPM unico: il live non segue sempre il click con precisione.
- Tonalità.
- **Sezioni** (intro, strofa, ritornello, assolo, …): modificabili, rinominabili, divisibili/unibili, confini agganciati alla griglia delle battute.

## 4. Separazione stem
- Band a una chitarra: `chitarra` + `resto`.
- Band a due chitarre: `chitarra solista` + `chitarra ritmica` + `resto`.
- Motore di separazione sostituibile, scelto per band, separazione sempre **per brano** (~5 min):
  - **On-device** (Demucs 6 stem): produce un'unica traccia chitarra. In una band a due chitarre i ruoli si mappano così: assolo dell'altro → chitarra accesa (anche se sotto c'è la ritmica), mio assolo / default → spenta.
  - **MVSEP** (API, token personale): `MVSep Guitar` (sep_type 31) e `MVSep Lead/Rhythm Guitar` (sep_type 101) → stem solista + ritmica.
- In futuro: import diretto di stem multitraccia (fuori scope ora).

## 5. Mixer e ruoli per sezione
- Default: **tutte le tracce chitarra mute**.
- Ruolo per sezione:
  - band a una chitarra: chitarra mutata / chitarra attiva;
  - band a due chitarre: "Assolo di {altro chitarrista}" (solista on, ritmica off), "Mio assolo" (ritmica on, solista off), "Entrambe mute", "Entrambe attive".
- La scelta è salvata per sezione; micro-fade ai confini per evitare click.
- Volumi per traccia: resto, chitarra/e, click, counter.

## 6. Riproduzione e studio
- **Brano singolo**.
- **Show completo**: tutta la scaletta in ordine, con timer tra i brani e la nota di transizione mostrata durante la pausa.
- **Studio concentrato**: solo le sezioni marcate come difficili, in ordine di scaletta, con fade-out/fade-in.
  - Pre-roll configurabile (N battute prima della sezione).
  - Filtro facoltativo per livello di padronanza.
- **Ripasso intelligente** (alternativa): ripetizione spaziata basata sulla padronanza.
- **Loop** A-B / di sezione.
- **Speed trainer**: velocità iniziale, incremento per ripetizione, velocità finale.
- **Metronomo sovrapponibile**, allineato alla mappa del tempo.
- **Conteggio iniziale** configurabile (numero di battute/beat).
- Livello di padronanza per sezione (🔴🟡🟢).
- Schermo sempre acceso durante la riproduzione.

## 7. Strumenti
- Accordatore integrato.

## 8. Storage e sync
- Offline-first: tutto funziona senza rete; il sync avviene quando c'è connessione.
- Audio in Opus. Obiettivo **≤ 200 MB per 2 ore di show** (stima nelle note tecniche).
- Cloud gratuito o dentro le quote gratuite.

## Fuori scope (per ora)
Statistiche, condivisione con la band, pedali/MIDI, registrazione di sé, materiale di supporto (tab/note), riconoscimento accordi, filtri di ripasso oltre la padronanza, import multitraccia.

---

## Note tecniche

### Budget spazio (2 h = 7200 s, Opus)
| Traccia | Formato | kbps | MB |
|---|---|---|---|
| Resto (band senza chitarre) | stereo | 64 | ~58 |
| Chitarra solista | mono | 40 | ~36 |
| Chitarra ritmica | mono | 40 | ~36 |
| Click | mono | 16 | ~14 |
| Counter | mono | 16 | ~14 |
| **Totale** | | | **~158 MB** |

L'originale stereo non va conservato: si ricostruisce come resto + chitarre.

### Separazione solista/ritmica (rischio principale)
- I modelli open (Demucs `htdemucs_6s`, BS-RoFormer 6 stem) danno **una sola** traccia chitarra.
- Nessun modello open lead/rhythm; MVSEP ne offre uno via API (sep_type 101).
- Decisione (2026-12-14): architettura ibrida. On-device = una sola traccia chitarra (nessuno split stereo); MVSEP per solista/ritmica. Un modello proprio resta un'opzione futura.

### Misure e decisioni di implementazione (2026-12-14)
- **minSdk 36** (dispositivi personali tutti aggiornati: Xiaomi Pad 6, Pixel 8). Elaborazione in foreground service `mediaProcessing`.
- **Demucs on-device** (demucs.cpp, htdemucs_6s, Eigen senza BLAS), versione originale: sul Pad 6 (SD870) ~9 s di calcolo per secondo di audio e ~2 GB di picco. Dopo l'ottimizzazione multi-core (GEMM a blocchi su 4 thread fissati sui core grandi, normalizzazioni e copie parallelizzate, attention a blocchi; output identico, SNR 85 dB): ~1,1–1,3 s per secondo di audio e ~0,85 GB di picco. Nell'app: brano di prova di 40 s in ~70 s totali; un brano di 5 min ≈ 6 min (più a tablet caldo). Prossimi margini: GEMM fp16 NEON (~1,3–1,5x), GPU Vulkan/OpenCL (lavoro grosso).
- **MVSEP**: un solo job `sep_type 101` (Lead/Rhythm, two-stage) lavora sul mix intero e restituisce `lead-guitar`, `rhythm-guitar`, `all-guitar`, `no-guitar`; per una chitarra sola `sep_type 31` (BS Roformer SW). Upload in FLAC generato dal mix, output FLAC 16 bit, verifica automatica dell'allineamento.
- **Opus**: resto 64 kbps stereo, chitarre 48 kbps stereo, click/counter 24 kbps mono.

### Stack
- Kotlin, Jetpack Compose (layout adattivi), Room, WorkManager (elaborazioni lunghe in un foreground service).
- Motore audio nativo: Oboe (C++) con mix multi-stem sincronizzato e time-stretch/pitch-shift tramite Signalsmith Stretch (MIT).
- Decodifica/codifica Opus: MediaCodec (encoder Opus da API 29), container Ogg.
- Analisi: beat tracking + novelty/self-similarity per le sezioni + key detection su cromagramma, in C++/Kotlin on-device.
- Cloud: Firebase (Auth + Firestore per i metadati + Storage per l'audio). Storage richiede il piano Blaze, ma con ~5 GB di quota gratuita e un budget alert l'uso personale dovrebbe restare a costo zero (verificare le quote attuali).

### Account e sync cloud (decisioni del 2026-12-15)
- **Account facoltativo**: accesso con Google (Credential Manager → Firebase Auth). Senza account l'app funziona tutta offline; con l'account si sincronizza tutto, audio compreso.
- **Modello cloud centrato sulla band** (per la futura condivisione con l'altro chitarrista): collezioni Firestore `bands`, `songs` (con `bandId`) e `sections` (con `songId` e `bandId`); ogni documento ha `ownerUid` e `members`, così regole e query non richiedono letture extra. Le cancellazioni sono logiche (`deleted: true`). Audio in Cloud Storage sotto `bands/{band}/songs/{brano}/{file}`.
- **Dati personali di studio** (ruoli, difficile, padronanza, ripetizione spaziata) per ora restano sui documenti delle sezioni: con la condivisione andranno separati per utente.
- **Locale**: ogni riga ha un `cloudId` (UUID), `updatedAt` e `syncedAt` (da sincronizzare se `updatedAt > syncedAt`). Trigger SQLite segnano le modifiche ai campi sincronizzati e scrivono le cancellazioni (tombstone, cascate comprese); il sync scrive i valori remoti con i trigger disattivati. Lo stato di elaborazione e le cache PCM restano locali.
- **Algoritmo**: offline-first, last-write-wins per documento su `updatedAt` (utente singolo, più dispositivi). Pull incrementale (watermark sull'ora del server), poi push delle modifiche e delle cancellazioni, poi l'audio. Al primo accesso su un dispositivo con dati locali: unione (i dati locali vengono caricati, quelli del cloud scaricati; band con lo stesso nome create separatamente restano distinte).
- **Audio**: caricato in background (di default solo su Wi-Fi), scaricato solo su richiesta (aprendo il brano o con "Scarica tutto l'audio"). I brani presenti solo nel cloud compaiono in scaletta come "Nel cloud"; show, studio concentrato e ripasso li saltano e lo segnalano.
- Cloud Storage richiede il piano Blaze: finché non è attivo, i dati si sincronizzano comunque e l'audio resta in attesa.
