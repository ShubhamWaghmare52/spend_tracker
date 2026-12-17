package com.shubham.spendtracker.parser

/**
 * Links a personal UPI ID to the person's full name when the ID spells it: "pranavbhosale2001@oksbi" is
 * "Pranav Amar Bhosale" when that name is already on other payments (a UPI app named the person without
 * their ID). Only an unambiguous match counts, so two people with similar names are never joined.
 */
object HandleNames {
    /** Shorter handles spell too many names to be sure of one. */
    private const val MIN_LETTERS = 8

    /** The lower-case letters of the user part of [vpa] ("pranavbhosale2001-2@oksbi" → "pranavbhosale"). */
    fun letters(vpa: String?): String? {
        val v = vpa?.trim()?.lowercase() ?: return null
        val at = v.indexOf('@')
        if (at <= 0 || '*' in v || ' ' in v) return null
        return v.substring(0, at).filter { it in 'a'..'z' }.takeIf { it.length >= MIN_LETTERS }
    }

    /** The one name in [names] that [vpa] spells (first + last, last + first, or all of it), or null. */
    fun nameFor(vpa: String?, names: Collection<String>): String? {
        val handle = letters(vpa) ?: return null
        val matches = names.asSequence()
            .map { it.trim() }
            .filter { ' ' in it && '@' !in it && Categorizer.looksLikePerson(it) }
            .filter { spelledBy(handle, it) }
            .distinctBy { it.lowercase() }
            .take(2)
            .toList()
        return matches.singleOrNull()
    }

    private fun spelledBy(handle: String, name: String): Boolean {
        val words = name.lowercase().split(' ').filter { it.isNotEmpty() }
        if (words.size < 2 || words.any { w -> w.any { it !in 'a'..'z' } }) return false
        val first = words.first()
        val last = words.last()
        return handle == first + last || handle == last + first || handle == words.joinToString("")
    }
}
