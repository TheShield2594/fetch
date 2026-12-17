package com.fetch.tv.core.streams

/**
 * How each source answered a sources search: the Android TV's `SourceChipStatus`, as its
 * player's Sources panel shows it on the addon chips.
 */
enum class SourceStatus(
    /** The Android TV's label for it ("timed out"), shown after the source's name. */
    val label: String
) {
    LOADING("loading"),
    SUCCESS(""),
    ERROR("failed"),
    TIMED_OUT("timed out"),
    /** Answered, but only with streams Fetch can't play (torrents without a debrid key). */
    UNPLAYABLE_ONLY("torrents only"),
    /** Answered "nothing for this title": done, but not a failure. */
    NO_RESULTS("no results");

    /** The source gave nothing to play, or hasn't answered: the panel names it. */
    val isNoted: Boolean get() = this != SUCCESS
}

object SourceStatusRules {
    /** One source's answer: how many streams it gave, how many of them Fetch can play, and its error. */
    data class Answer(val name: String, val streams: Int, val playable: Int, val error: String?)

    /**
     * Each source's status, in [expected] order (the addons asked), then any other that answered
     * (a media server) in answer order. One that hasn't answered is loading until the search
     * has [finished], then timed out, as the Android TV marks chips still loading at the end.
     */
    fun statuses(expected: List<String>, answers: List<Answer>, finished: Boolean): List<Pair<String, SourceStatus>> {
        val byName = LinkedHashMap<String, Answer>()
        answers.forEach { byName[it.name] = it }
        val names = (expected + answers.map { it.name }).distinct()
        return names.map { name ->
            val answer = byName[name]
            name to when {
                answer == null -> if (finished) SourceStatus.TIMED_OUT else SourceStatus.LOADING
                else -> of(answer)
            }
        }
    }

    /** One answer's status. A plain string search for the timeout: addon text is never a pattern here. */
    fun of(answer: Answer): SourceStatus = when {
        answer.error != null && answer.error.contains("timed out", ignoreCase = true) -> SourceStatus.TIMED_OUT
        answer.error != null -> SourceStatus.ERROR
        answer.streams == 0 -> SourceStatus.NO_RESULTS
        answer.playable == 0 -> SourceStatus.UNPLAYABLE_ONLY
        else -> SourceStatus.SUCCESS
    }
}
