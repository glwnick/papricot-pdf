// SPDX-FileCopyrightText: 2026 The Papricot Authors
// SPDX-License-Identifier: AGPL-3.0-or-later

package eu.gn33.papricot.feature.viewer

import com.google.common.truth.Truth.assertThat
import eu.gn33.papricot.core.engine.api.DocumentDamagedException
import eu.gn33.papricot.core.engine.api.DocumentEdit
import eu.gn33.papricot.core.engine.api.EditResult
import eu.gn33.papricot.core.engine.api.EditState
import eu.gn33.papricot.core.engine.api.EngineDiedException
import eu.gn33.papricot.core.model.AnnotationContent
import eu.gn33.papricot.core.model.AnnotationId
import eu.gn33.papricot.core.model.AnnotationKind
import eu.gn33.papricot.core.model.PageIndex
import eu.gn33.papricot.core.model.Rect
import eu.gn33.papricot.core.storage.EditStep
import kotlinx.coroutines.test.runTest
import org.junit.Test

class EditReplayTest {
    /** Edits as an engine got them, giving each added annotation the next id from [nextId]. */
    private class Engine(var nextId: Int = 100, val refuse: (DocumentEdit) -> Exception? = { null }) {
        val made = mutableListOf<DocumentEdit>()
        var savesAside = 0

        suspend fun edit(step: EditStep.Edit): EditResult {
            val edit = step.edit
            refuse(edit)?.let { throw it }
            made += edit
            val added = if (edit is DocumentEdit.AddAnnotation) AnnotationId(nextId++) else null
            return EditResult(emptyList(), EditState(canUndo = true, hasUnsavedChanges = true), added)
        }

        suspend fun saveAside(): Boolean {
            savesAside++
            return true
        }
    }

    @Test
    fun idsTheEngineGaveBeforeAreMappedToThoseItGivesNow() = runTest {
        val engine = Engine(nextId = 100)
        val steps = listOf(
            EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE), added = AnnotationId(40)),
            EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE.copy(inReplyTo = AnnotationId(40))), added = AnnotationId(41)),
            EditStep.Edit(DocumentEdit.ChangeAnnotation(PAGE, AnnotationId(40), NOTE.copy(text = "Changed"))),
            // An annotation of the file keeps its id.
            EditStep.Edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(7)))),
            EditStep.Edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(41)))),
        )

        assertThat(replay(steps, engine::edit, engine::saveAside)).isTrue()

        assertThat(engine.made).containsExactly(
            DocumentEdit.AddAnnotation(PAGE, NOTE),
            DocumentEdit.AddAnnotation(PAGE, NOTE.copy(inReplyTo = AnnotationId(100))),
            DocumentEdit.ChangeAnnotation(PAGE, AnnotationId(100), NOTE.copy(text = "Changed")),
            DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(7))),
            DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(101))),
        ).inOrder()
    }

    @Test
    fun savesIntoPrivateStorageAreMadeAgainWhereTheyWere() = runTest {
        val engine = Engine()
        val first = EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE), added = AnnotationId(5))
        val then = EditStep.Edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(5))))
        var savedAfter = -1
        val saveAside: suspend () -> Boolean = {
            savedAfter = engine.made.size
            true
        }

        assertThat(replay(listOf(first, EditStep.SavedAside, then), engine::edit, saveAside)).isTrue()

        assertThat(savedAfter).isEqualTo(1)
        assertThat(engine.made.last()).isEqualTo(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(100))))
    }

    @Test
    fun aRefusedEditStopsTheReplayWithWhatCameBeforeMade() = runTest {
        for (refusal in listOf(IllegalArgumentException("No such annotation"), DocumentDamagedException(PAGE, RuntimeException()))) {
            val engine = Engine { if (it is DocumentEdit.DeleteAnnotations) refusal else null }
            val steps = listOf(
                EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE)),
                EditStep.Edit(DocumentEdit.DeleteAnnotations(PAGE, listOf(AnnotationId(3)))),
                EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE)),
            )
            assertThat(replay(steps, engine::edit, engine::saveAside)).isFalse()
            assertThat(engine.made).hasSize(1)
        }
    }

    @Test
    fun aSaveThatFailsStopsTheReplay() = runTest {
        val engine = Engine()
        val steps = listOf(EditStep.SavedAside, EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE)))
        assertThat(replay(steps, engine::edit) { false }).isFalse()
        assertThat(engine.made).isEmpty()
    }

    @Test
    fun theEngineStoppingIsNotARefusal() = runTest {
        val engine = Engine { EngineDiedException() }
        val steps = listOf(EditStep.Edit(DocumentEdit.AddAnnotation(PAGE, NOTE)))
        val thrown = runCatching { replay(steps, engine::edit, engine::saveAside) }.exceptionOrNull()
        assertThat(thrown).isInstanceOf(EngineDiedException::class.java)
    }

    private companion object {
        val PAGE = PageIndex(0)
        val NOTE = AnnotationContent(AnnotationKind.Text, Rect(10f, 10f, 30f, 30f), text = "Note")
    }
}
