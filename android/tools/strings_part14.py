# -*- coding: utf-8 -*-
"""Transcripts and search (iOS 1.1.9/1.1.10, Pro).

Lifted from iOS's String Catalog where the text is the same. The copy about
where the work is done is Android's own: iOS can fall back to Apple's servers
for some languages; Android never does, and needs Android 13 to read a file.
"""
import strings_part13  # noqa: F401  (registers every part)
from strings_part1 import STRINGS, src, new

src("transcribe_title", "Transcribe")
src("transcribe_action", "Transcribe")
src("transcribe_again", "Transcribe again")
src("transcript_header", "Transcript")
src("transcript_none", "No speech was found.")
src("transcribed_badge", "Transcribed")
src("transcribe_language", "Language")
src("transcribe_start", "Start")
src("transcribe_progress", "Transcribing… %lld%%")
src("transcript_footer", "%@ · automatic, check it against the recording")
src("report_transcript", "Transcript (automatic, %@)")
src("search_locked_title", "Search is a Witness Pro feature")
src("search_locked_body",
    "Pro transcribes your recordings and lets you search everything that was said, across every case.")

# Replaces the iOS wording ("Search transcripts and notes" is the same text).
src("cases_search_hint", "Search transcripts and notes")

new("transcript_footer_locked",
    "Witness Pro transcribes recordings on your phone, in the language you choose, and makes them searchable.",
    "Witness Pro trascrive le registrazioni sul telefono, nella lingua che scegli, e le rende ricercabili.",
    "Witness Pro transcribe las grabaciones en tu teléfono, en el idioma que elijas, y las hace buscables.",
    "Witness Pro transcrit les enregistrements sur votre téléphone, dans la langue de votre choix, et les rend consultables.",
    "Witness Pro transkribiert Aufnahmen auf deinem Handy, in der Sprache deiner Wahl, und macht sie durchsuchbar.")
new("transcribe_on_device_note",
    "Transcribed on this phone. The audio never leaves it.",
    "Trascritto su questo telefono. L'audio non lo lascia mai.",
    "Transcrito en este teléfono. El audio nunca sale de él.",
    "Transcrit sur ce téléphone. L'audio ne le quitte jamais.",
    "Auf diesem Handy transkribiert. Das Audio verlässt es nie.")
new("transcribe_download_note",
    "This language's pack isn't on the phone yet. Start asks Android to download it; try again when it has finished.",
    "Il pacchetto di questa lingua non è ancora sul telefono. Avvia chiede ad Android di scaricarlo; riprova quando ha finito.",
    "El paquete de este idioma aún no está en el teléfono. Iniciar pide a Android que lo descargue; inténtalo de nuevo cuando termine.",
    "Le pack de cette langue n'est pas encore sur le téléphone. Démarrer demande à Android de le télécharger ; réessayez une fois terminé.",
    "Das Sprachpaket ist noch nicht auf dem Handy. Start bittet Android, es herunterzuladen; versuche es danach erneut.")
new("transcribe_keep_open",
    "Keep Witness open while it works. A long recording can take several minutes.",
    "Tieni aperto Witness mentre lavora. Una registrazione lunga può richiedere diversi minuti.",
    "Mantén Witness abierto mientras trabaja. Una grabación larga puede tardar varios minutos.",
    "Gardez Witness ouvert pendant le traitement. Un long enregistrement peut prendre plusieurs minutes.",
    "Lass Witness geöffnet, während es arbeitet. Eine lange Aufnahme kann mehrere Minuten dauern.")
new("transcribe_checking", "Checking languages…", "Controllo delle lingue…", "Comprobando idiomas…",
    "Vérification des langues…", "Sprachen werden geprüft…")
new("transcribe_no_languages",
    "No languages are available on this phone.",
    "Nessuna lingua è disponibile su questo telefono.",
    "No hay idiomas disponibles en este teléfono.",
    "Aucune langue n'est disponible sur ce téléphone.",
    "Auf diesem Handy sind keine Sprachen verfügbar.")
new("transcribe_needs_android_13",
    "Transcribing needs Android 13 or later.",
    "Per trascrivere serve Android 13 o successivo.",
    "Transcribir requiere Android 13 o posterior.",
    "La transcription nécessite Android 13 ou une version plus récente.",
    "Für die Transkription ist Android 13 oder neuer nötig.")
new("transcribe_no_on_device",
    "This phone has no speech recognition that works on the device, and Witness never sends audio to a server to transcribe it.",
    "Questo telefono non ha un riconoscimento vocale che funzioni sul dispositivo, e Witness non invia mai l'audio a un server per trascriverlo.",
    "Este teléfono no tiene reconocimiento de voz que funcione en el dispositivo, y Witness nunca envía audio a un servidor para transcribirlo.",
    "Ce téléphone n'a pas de reconnaissance vocale fonctionnant sur l'appareil, et Witness n'envoie jamais l'audio à un serveur pour le transcrire.",
    "Dieses Handy hat keine Spracherkennung, die auf dem Gerät läuft, und Witness sendet nie Audio zur Transkription an einen Server.")
new("transcribe_no_audio",
    "This recording has no sound to transcribe.",
    "Questa registrazione non ha audio da trascrivere.",
    "Esta grabación no tiene sonido que transcribir.",
    "Cet enregistrement n'a pas de son à transcrire.",
    "Diese Aufnahme enthält keinen Ton zum Transkribieren.")
new("transcribe_timed_out",
    "Transcribing took too long. Try again.",
    "La trascrizione ha richiesto troppo tempo. Riprova.",
    "La transcripción tardó demasiado. Inténtalo de nuevo.",
    "La transcription a pris trop de temps. Réessayez.",
    "Die Transkription hat zu lange gedauert. Versuche es erneut.")
new("transcribe_language_missing",
    "This language isn't on the phone yet. Witness has asked Android to download it; try again in a few minutes.",
    "Questa lingua non è ancora sul telefono. Witness ha chiesto ad Android di scaricarla; riprova tra qualche minuto.",
    "Este idioma aún no está en el teléfono. Witness ha pedido a Android que lo descargue; inténtalo de nuevo en unos minutos.",
    "Cette langue n'est pas encore sur le téléphone. Witness a demandé à Android de la télécharger ; réessayez dans quelques minutes.",
    "Diese Sprache ist noch nicht auf dem Handy. Witness hat Android gebeten, sie herunterzuladen; versuche es in ein paar Minuten erneut.")
new("transcribe_permission",
    "Witness can't use the microphone for speech recognition. Turn the microphone on for Witness in Settings.",
    "Witness non può usare il microfono per il riconoscimento vocale. Attiva il microfono per Witness nelle Impostazioni.",
    "Witness no puede usar el micrófono para el reconocimiento de voz. Activa el micrófono para Witness en Ajustes.",
    "Witness ne peut pas utiliser le micro pour la reconnaissance vocale. Activez le micro pour Witness dans les Réglages.",
    "Witness kann das Mikrofon nicht für die Spracherkennung nutzen. Aktiviere das Mikrofon für Witness in den Einstellungen.")
new("transcribe_failed",
    "Transcribing failed (error %d).",
    "Trascrizione non riuscita (errore %d).",
    "La transcripción falló (error %d).",
    "La transcription a échoué (erreur %d).",
    "Transkription fehlgeschlagen (Fehler %d).")
