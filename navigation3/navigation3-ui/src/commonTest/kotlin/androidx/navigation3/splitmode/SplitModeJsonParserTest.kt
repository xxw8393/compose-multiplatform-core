/*
 * Copyright 2025-2025 Huawei Device Co., Ltd. and Kotlin Programming Language contributors.
 * Use of this source code is governed by the Apache 2.0 license that can be found in the license/LICENSE.txt file.
 */

package androidx.navigation3.splitmode

import androidx.kruth.assertThat
import kotlin.test.Test

class SplitModeJsonParserTest {

    @Test
    fun parseJsonObjectFields_simpleObject_returnsFields() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"a":"1","b":"2"}""")
        assertThat(result).isNotNull()
        assertThat(result!!.keys).containsExactly("a", "b").inOrder()
        assertThat(result["a"]).isEqualTo("\"1\"")
        assertThat(result["b"]).isEqualTo("\"2\"")
    }

    @Test
    fun parseJsonObjectFields_emptyObject_returnsEmptyMap() {
        val result = SplitModeJsonParser.parseJsonObjectFields("{}")
        assertThat(result).isNotNull()
        assertThat(result).isEmpty()
    }

    @Test
    fun parseJsonObjectFields_withWhitespace_returnsFields() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{ "a" : "1" , "b" : "2" }""")
        assertThat(result).isNotNull()
        assertThat(result!!.keys).containsExactly("a", "b").inOrder()
    }

    @Test
    fun parseJsonObjectFields_nestedObject_returnsRawNestedValue() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"outer":{"inner":"value"}}""")
        assertThat(result).isNotNull()
        assertThat(result!!["outer"]).isEqualTo("""{"inner":"value"}""")
    }

    @Test
    fun parseJsonObjectFields_arrayValue_returnsRawArrayValue() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"pages":["a","b"]}""")
        assertThat(result).isNotNull()
        assertThat(result!!["pages"]).isEqualTo("""["a","b"]""")
    }

    @Test
    fun parseJsonObjectFields_escapedQuoteInKey_decodesCorrectly() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"a\"b":"1"}""")
        assertThat(result).isNotNull()
        assertThat(result!!).containsKey("a\"b")
    }

    @Test
    fun parseJsonObjectFields_valueWithCommaInString_doesNotSplit() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"a":"x,y","b":"z"}""")
        assertThat(result).isNotNull()
        assertThat(result!!["a"]).isEqualTo("\"x,y\"")
        assertThat(result["b"]).isEqualTo("\"z\"")
    }

    @Test
    fun parseJsonObjectFields_valueWithBraceInString_doesNotCountAsNesting() {
        val result = SplitModeJsonParser.parseJsonObjectFields("""{"a":"{not nested}","b":"2"}""")
        assertThat(result).isNotNull()
        assertThat(result!!["a"]).isEqualTo("\"{not nested}\"")
        assertThat(result["b"]).isEqualTo("\"2\"")
    }

    @Test
    fun parseJsonObjectFields_notAnObject_returnsNull() {
        assertThat(SplitModeJsonParser.parseJsonObjectFields(""""string"""")).isNull()
        assertThat(SplitModeJsonParser.parseJsonObjectFields("123")).isNull()
        assertThat(SplitModeJsonParser.parseJsonObjectFields("[1,2]")).isNull()
    }

    @Test
    fun parseJsonObjectFields_multipleFieldsWithNestedObjects_preservesOrder() {
        val json = """{"ratio":"1|2","isDraggable":"true","nested":{"x":"y"}}"""
        val result = SplitModeJsonParser.parseJsonObjectFields(json)
        assertThat(result).isNotNull()
        assertThat(result!!.keys).containsExactly("ratio", "isDraggable", "nested").inOrder()
        assertThat(result["nested"]).isEqualTo("""{"x":"y"}""")
    }
}
