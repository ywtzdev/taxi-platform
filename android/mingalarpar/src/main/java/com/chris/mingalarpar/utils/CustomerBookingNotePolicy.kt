package com.chris.mingalarpar.utils

/** Optional requirements are ordinary customer notes and never fare inputs. */
object CustomerBookingNotePolicy {
    val labels = listOf("လူပို", "ကုန်ပို", "Pet")

    fun compose(selected: Set<String>, freeNote: String): String =
        (labels.filter { it in selected }.joinToString(" ") { "[$it]" } +
            " " + freeNote.trim()).trim().take(1000)
}
