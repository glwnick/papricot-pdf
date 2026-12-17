// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.core.storage

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.PageIndex
import org.junit.Test

class KeptEditsTest {
    private fun inEffect(vararg steps: EditStep) = KeptEdits(FileFingerprint(1, null, ""), sameVersion = true, steps.toList()).inEffect()

    @Test
    fun editsAreMadeAgainInOrder() {
        assertThat(inEffect(A, B, C)).containsExactly(A, B, C).inOrder()
    }

    @Test
    fun undoneEditsAreLeftOutAndRedoneOnesKept() {
        assertThat(inEffect(A, B, C, EditStep.Undo, EditStep.Undo)).containsExactly(A)
        assertThat(inEffect(A, B, C, EditStep.Undo, EditStep.Undo, EditStep.Redo)).containsExactly(A, B).inOrder()
        assertThat(inEffect(A, EditStep.Undo, EditStep.Redo, EditStep.Undo)).isEmpty()
    }

    @Test
    fun anEditAfterAnUndoDropsWhatCouldBeRedone() {
        assertThat(inEffect(A, B, EditStep.Undo, C, EditStep.Redo)).containsExactly(A, C).inOrder()
    }

    @Test
    fun undoStopsAtASaveAsTheEngineDoes() {
        val steps = inEffect(A, EditStep.SavedAside, B, EditStep.Undo, EditStep.Undo, EditStep.Undo, C)
        assertThat(steps).containsExactly(A, EditStep.SavedAside, C).inOrder()
        assertThat(inEffect(A, B, EditStep.Undo, EditStep.SavedAside, EditStep.Redo)).containsExactly(A, EditStep.SavedAside).inOrder()
    }

    @Test
    fun undoAndRedoWithNothingToTakeBackChangeNothing() {
        assertThat(inEffect(EditStep.Undo, EditStep.Redo, A, EditStep.Redo)).containsExactly(A)
    }

    private companion object {
        val A = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationId(1))))
        val B = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationId(2))))
        val C = EditStep.Edit(DocumentEdit.DeleteAnnotations(PageIndex(0), listOf(AnnotationId(3))))
    }
}
