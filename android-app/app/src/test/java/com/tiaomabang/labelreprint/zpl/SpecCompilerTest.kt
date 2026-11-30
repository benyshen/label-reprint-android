package com.tiaomabang.labelreprint.zpl

import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * spec 编译器黄金用例：与 Python 参考实现（E:/workspace/nl2zpl/spec_io.py）逐字节比对。
 *
 * 用例由 Python 生成后在真机（ZR668 203dpi）上实际打印验证过，所以这里比的是"印得对"的 ZPL，
 * 不是"看起来像"的 ZPL。
 */
class SpecCompilerTest {

    private fun cases(): List<Pair<String, String>> {
        val json = javaClass.classLoader!!.getResourceAsStream("spec_cases.json")!!.readBytes()
            .toString(Charsets.UTF_8)
        val root = ObjectMapper().readTree(json)
        return root.map { it["name"].asText() to it["spec"].asText() }
    }

    private fun expected(): List<String> {
        val json = javaClass.classLoader!!.getResourceAsStream("spec_cases.json")!!.readBytes()
            .toString(Charsets.UTF_8)
        return ObjectMapper().readTree(json).map { it["zpl"].asText() }
    }

    @Test
    fun goldenCasesMatchPython() {
        val names = cases()
        val want = expected()
        assertTrue("用例为空", names.isNotEmpty())
        names.forEachIndexed { i, (name, spec) ->
            val r = SpecCompiler.compile(spec)
            assertTrue("$name 编译失败：${r.error}", r.ok)
            assertEquals(name, want[i].replace("\r\n", "\n"), r.zpl.replace("\r\n", "\n"))
        }
    }

    /** 模型真实输出（不是手写 spec）：两端编译器必须给出同一段 ZPL */
    @Test
    fun liveModelOutputMatches() {
        val json = javaClass.classLoader!!.getResourceAsStream("spec_live.json")!!.readBytes()
            .toString(Charsets.UTF_8)
        val root = ObjectMapper().readTree(json)
        assertTrue("live 用例为空", root.size() > 0)
        root.forEach {
            val name = it["name"].asText()
            val r = SpecCompiler.compile(it["spec"].asText())
            assertTrue("$name 编译失败：${r.error}", r.ok)
            assertEquals(name, it["zpl"].asText().replace("\r\n", "\n"), r.zpl.replace("\r\n", "\n"))
        }
    }

    @Test
    fun gs1CheckDigit() {
        assertTrue(SpecCompiler.gs1Check("6901234567892"))
        assertTrue(!SpecCompiler.gs1Check("6901234567891"))
        assertTrue(SpecCompiler.gs1Check("012345678905"))
    }

    @Test
    fun rejectsBadSpec() {
        assertTrue(!SpecCompiler.compile("MODE:SPEC\n{\"dpi\":144,\"w\":60,\"h\":40}").ok)
        assertTrue(!SpecCompiler.compile("MODE:SPEC\n{\"dpi\":203,\"w\":2,\"h\":40}").ok)
        assertTrue(!SpecCompiler.compile("MODE:SPEC\n{\"dpi\":203,\"w\":60,\"h\":40}\n{\"t\":\"zzz\"}").ok)
        assertTrue(!SpecCompiler.compile("不是说明").ok)
    }
}
