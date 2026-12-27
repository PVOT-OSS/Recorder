/*
 * SPDX-FileCopyrightText: Saalim Quadri <danascape@gmail.com>
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.quality

import com.lemonappdev.konsist.api.Konsist
import com.lemonappdev.konsist.api.verify.assertFalse
import com.lemonappdev.konsist.api.verify.assertTrue
import org.junit.Test

class HouseRulesTest {
    private val scope =
        Konsist.scopeFromProject().slice {
            !it.projectPath.removePrefix("/").startsWith("PvotLib/")
        }

    @Test
    fun `code never spells out a fully qualified name`() {
        scope.files.assertFalse { file -> codeLines(file.text).any(QUALIFIED::containsMatchIn) }
    }

    @Test
    fun `code never forces a nullable value`() {
        scope.files.assertFalse { file -> codeLines(file.text).any { it.contains("!!") } }
    }

    @Test
    fun `files sit in the directory of their app package`() {
        scope.files
            .filter { it.path.contains(KOTLIN_SOURCES) }
            .filterNot { it.path.contains(BUILD_LOGIC) }
            .assertTrue { file ->
                val packageName = file.packagee?.name.orEmpty()
                val directory = file.path.substringAfter(KOTLIN_SOURCES).substringBeforeLast('/')
                (packageName == APP_PACKAGE || packageName.startsWith("$APP_PACKAGE.")) &&
                    directory == packageName.replace('.', '/')
            }
    }

    @Test
    fun `tests assert with assertk`() {
        scope.files.assertFalse { file ->
            file.hasImport {
                it.name.startsWith("org.junit.Assert") ||
                    it.name.startsWith("junit.framework") ||
                    it.name.startsWith("kotlin.test")
            }
        }
    }

    private companion object {
        const val APP_PACKAGE = "org.prauga.recorder"
        const val KOTLIN_SOURCES = "/java/"
        const val BUILD_LOGIC = "/build-logic/"

        val QUALIFIED =
            Regex(
                """\b(?:org|com|android|androidx|java|javax|kotlinx|dagger)""" +
                    """(?:\.[a-z][a-z0-9_]*)+\.[A-Z]"""
            )

        fun codeLines(text: String): Sequence<String> =
            text
                .lineSequence()
                .filterNot { it.startsWith("package ") || it.startsWith("import ") }
                .map(::code)

        fun code(line: String): String =
            line.replace(Regex(""""(?:[^"\\]|\\.)*""""), "\"\"").substringBefore("//").let {
                val start = it.trimStart()
                if (start.startsWith("*") || start.startsWith("/*")) "" else it
            }
    }
}
