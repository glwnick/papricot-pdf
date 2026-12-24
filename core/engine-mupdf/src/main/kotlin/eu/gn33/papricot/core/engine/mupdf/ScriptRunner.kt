// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.engine.mupdf

import com.artifex.mupdf.fitz.PDFDocument
import com.artifex.mupdf.fitz.PDFDocument.JsEventListener
import eu.gn33.papricot.core.engine.api.FormScripts
import eu.gn33.papricot.core.engine.api.ScriptButton
import eu.gn33.papricot.core.engine.api.ScriptButtons
import eu.gn33.papricot.core.engine.api.ScriptMessage
import eu.gn33.papricot.core.engine.api.ScriptOutcome
import java.util.concurrent.TimeUnit

/**
 * Runs the scripts of [document]'s form while its fields are filled (docs/adr/0053-form-scripts.md), each fill as one
 * [Run]. MuPDF's JavaScript is switched on by the first fill that needs it, inside that fill's operation, so what the
 * document's own scripts change as they load belongs to its step. A form without scripts never switches it on.
 *
 * MuPDF stops one script after ten million instructions, but a form may have thousands: once a fill took longer than
 * [MAX_NANOS], or its scripts failed, they are given up for good, and the form keeps working without them. Used under the
 * document lock.
 */
internal class ScriptRunner(
    private val document: PDFDocument,
    givenUp: Boolean = false,
) {
    /** Whether the scripts of this document no longer run. */
    var givenUp: Boolean = givenUp
        private set

    private val hasActions: Boolean by lazy { FormStates.hasActions(document) }
    private var enabled = false
    private val listener = Messages()

    /** The page each widget is on, by object number, read once from the pages themselves, as no edit moves a widget. */
    private val widgetPages: Map<Int, Int> by lazy { readWidgetPages() }

    /**
     * What the form's fields said when the last fill was done, for the next one to compare with; null if anything else
     * changed the document since. A field changed unseen counts as changed by the next fill, and is drawn once more.
     */
    private var known: FormStates? = null

    /**
     * Begins a run as [scripts] say, inside the operation that fills in [widget], or resets the form if null; null if no
     * scripts run.
     */
    fun start(scripts: FormScripts, widget: Int?): Run? {
        if (scripts !is FormScripts.On || givenUp) {
            disable()
            forget()
            return null
        }
        if (!hasActions) return null
        // Switched on, MuPDF also runs the document's own scripts, which may set fields too.
        val compares = widget != null && (!enabled || FormStates.mayChange(document, widget))
        val before = if (compares) known ?: FormStates.read(document) else null
        return Run(scripts.answers, before).also { run ->
            listener.run = run
            if (!enabled) enable()
        }
    }

    /** Ends [run], whose fill was [made] or taken back; returns whether its scripts took so long that they are given up. */
    fun finish(run: Run, made: Boolean): Boolean {
        listener.run = null
        known = run.left(made)
        if (System.nanoTime() - run.started <= MAX_NANOS) return false
        giveUp()
        return true
    }

    /** The document changed otherwise than by a fill with scripts: its fields are read again when they are needed. */
    fun forget() {
        known = null
    }

    /** The scripts never run again in this document. */
    fun giveUp() {
        forget()
        givenUp = true
        disable()
    }

    private fun enable() {
        document.setJsEventListener(listener)
        document.enableJs()
        enabled = true
    }

    private fun disable() {
        if (!enabled) return
        listener.run = null
        document.disableJs()
        enabled = false
    }

    private fun readWidgetPages(): Map<Int, Int> = buildMap {
        for (page in 0 until document.countPages()) {
            document.findPage(page).using { dictionary ->
                dictionary.get("Annots").using { annotations ->
                    val count = if (annotations.isArray) minOf(annotations.size(), MAX_ON_PAGE) else 0
                    for (index in 0 until count) {
                        annotations.get(index).using { if (it.isIndirect) putIfAbsent(it.asIndirect(), page) }
                    }
                }
            }
        }
    }

    /** One fill's scripts: what they said, and what they changed since [before]; null if they can set only the filled field. */
    inner class Run(private val answers: List<ScriptButton>, private val before: FormStates?) {
        val started: Long = System.nanoTime()
        private val messages = mutableListOf<ScriptMessage>()
        private var asked = 0
        private var quiet = false

        /** The fields once calculated, and the objects of the form the fill writes to. */
        private var after: FormStates? = null
        private var written: Set<Int> = emptySet()

        /** The question no answer was given to, for which the fill is taken back. */
        var question: ScriptMessage? = null
            private set

        /** The outcome of a fill that is made, or [refused] by the field. */
        fun outcome(refused: Boolean, stopped: Boolean): ScriptOutcome =
            if (question != null) {
                ScriptOutcome(question = question, stopped = stopped)
            } else {
                ScriptOutcome(messages, refused = refused, stopped = stopped)
            }

        /** Runs [block] with whatever scripts say left out. */
        fun <T> quietly(block: () -> T): T {
            val before = quiet
            quiet = true
            try {
                return block()
            } finally {
                quiet = before
            }
        }

        /**
         * Runs the calculations the fill calls for, and returns the objects of the form that changed since it began: its
         * own field's, and those scripts set.
         */
        fun calculate(): Changes {
            document.calculate()
            if (before == null) return Changes(emptySet(), emptyMap(), emptySet())
            val after = before.readAgain(document)
            val changed = after.changedSince(before)
            val shown = after.below(changed)
            this.after = after
            written = shown
            val widgets = shown.filter(widgetPages::containsKey)
            return Changes(
                objects = changed,
                widgets = widgets.groupBy(widgetPages::getValue).mapValues { it.value.toSet() },
                choices = widgets.filterTo(HashSet(), after::hasOptions),
            )
        }

        /**
         * The form's fields now that the fill is [made] or taken back; null if unknown. A fill writes to the objects that
         * changed once more after its calculations, when they are drawn.
         */
        fun left(made: Boolean): FormStates? = if (made) after?.readAgain(document, written) else before

        /**
         * MuPDF keeps in mind that calculations are due even when the fill is taken back, and would run them when a page is
         * drawn next, outside any step: they run here, inside the operation about to be abandoned.
         */
        fun settle() = quietly { document.calculate() }

        /** Says [message], or asks it; returns the button chosen. */
        fun say(message: ScriptMessage): ScriptButton {
            val closed = message.buttons.closed
            when {
                quiet || question != null -> Unit
                !message.isQuestion -> if (messages.size < ScriptMessage.MAX_MESSAGES && !isExplained(message)) messages += message
                asked < answers.size -> return answers[asked++].takeIf { it in message.buttons.buttons } ?: closed
                asked < FormScripts.MAX_QUESTIONS -> question = message
            }
            return closed
        }
    }

    /**
     * What a fill and its scripts changed: the [objects] of the form, the numbers of the [widgets] that show them, by
     * page, and those of them that are [choices].
     */
    class Changes(val objects: Set<Int>, val widgets: Map<Int, Set<Int>>, val choices: Set<Int>)

    /** Hears what scripts say; what they say outside a [run], when MuPDF formats a value to draw it, goes nowhere. */
    private class Messages : JsEventListener {
        var run: Run? = null

        override fun onAlert(
            doc: PDFDocument,
            title: String?,
            message: String?,
            iconType: Int,
            buttonGroupType: Int,
            hasCheckbox: Boolean,
            checkboxMessage: String?,
            checkboxState: Boolean,
        ): JsEventListener.AlertResult {
            // The binding made this reference for the call, which a finalizer would let go without the document's lock.
            doc.destroy()
            val buttons = when (buttonGroupType) {
                JsEventListener.BUTTON_GROUP_OK_CANCEL -> ScriptButtons.OkCancel
                JsEventListener.BUTTON_GROUP_YES_NO -> ScriptButtons.YesNo
                JsEventListener.BUTTON_GROUP_YES_NO_CANCEL -> ScriptButtons.YesNoCancel
                else -> ScriptButtons.Ok
            }
            val chosen = run?.say(ScriptMessage(textOf(message), buttons)) ?: buttons.closed
            return JsEventListener.AlertResult().apply {
                buttonPressed = when (chosen) {
                    ScriptButton.Ok -> JsEventListener.BUTTON_OK
                    ScriptButton.Cancel -> JsEventListener.BUTTON_CANCEL
                    ScriptButton.Yes -> JsEventListener.BUTTON_YES
                    ScriptButton.No -> JsEventListener.BUTTON_NO
                }
                checkboxChecked = checkboxState
            }
        }
    }

    companion object {
        /** Far longer than any real form calculates, and short enough to wait for once. */
        private val MAX_NANOS = TimeUnit.SECONDS.toNanos(5)

        /** More annotations than any page has. */
        private const val MAX_ON_PAGE = 100_000

        /** What a script says, without the control characters no reader sees, and cut to the longest shown. */
        fun textOf(message: String?): String = message.orEmpty().replace("\r\n", "\n").replace('\r', '\n')
            .filter { it == '\n' || it == '\t' || !it.isISOControl() }.trim().take(ScriptMessage.MAX_TEXT)

        /**
         * MuPDF's own functions for Acrobat's checks (`js/util.js`) say that a value does not match, naming the field as
         * the file does ("topmostSubform[0].Page1[0].f1_01[0]"): the app says that itself, as the field refused the value.
         */
        private val EXPLAINED = Regex(
            """The (?:date/time|value) entered \(.*\) does not match the format .*of the field \[ .* ](?: should be .*)?""",
            RegexOption.DOT_MATCHES_ALL,
        )

        fun isExplained(message: ScriptMessage): Boolean = EXPLAINED.matches(message.text)
    }
}
