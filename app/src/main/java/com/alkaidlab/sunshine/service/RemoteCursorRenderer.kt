package com.alkaidlab.sunshine.service

import android.opengl.GLES20 as GL
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Original compact arrow, drawn on the encoder EGL surface; no CPU frame readback. */
internal class RemoteCursorRenderer {
    private var program = 0
    private var position = -1
    private var color = -1
    private var transform = -1
    private var failed = false
    private val outline = buffer(floatArrayOf(0f,0f, 0f,25f, 7f,19f, 0f,0f, 7f,19f, 18f,19f,
        7f,16f, 13f,29f, 17f,27f, 7f,16f, 17f,27f, 12f,16f))
    private val fill = buffer(floatArrayOf(2f,5f, 2f,20f, 7f,15f, 2f,5f, 7f,15f, 13f,17f,
        8f,17f, 13.5f,26f, 14.5f,25.5f, 8f,17f, 14.5f,25.5f, 11f,17f))
    private fun buffer(vertices: FloatArray) = ByteBuffer.allocateDirect(vertices.size * 4)
        .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(vertices); position(0) }

    private fun shader(type: Int, source: String): Int {
        val shader = GL.glCreateShader(type)
        GL.glShaderSource(shader, source)
        GL.glCompileShader(shader)
        val ok = IntArray(1)
        GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) { GL.glDeleteShader(shader); error("Cursor shader compile failed") }
        return shader
    }

    private fun initialize() {
        val vert = shader(GL.GL_VERTEX_SHADER, "attribute vec2 a; uniform vec4 t; void main(){gl_Position=vec4(a*t.zw+t.xy,0.0,1.0);}")
        var frag = 0
        var candidate = 0
        try {
            frag = shader(GL.GL_FRAGMENT_SHADER, "precision mediump float; uniform vec4 c; void main(){gl_FragColor=c;}")
            candidate = GL.glCreateProgram()
            GL.glAttachShader(candidate, vert); GL.glAttachShader(candidate, frag); GL.glLinkProgram(candidate)
            val ok = IntArray(1); GL.glGetProgramiv(candidate, GL.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0)
            position = GL.glGetAttribLocation(candidate, "a")
            color = GL.glGetUniformLocation(candidate, "c")
            transform = GL.glGetUniformLocation(candidate, "t")
            check(minOf(position, color, transform) >= 0)
            program = candidate; candidate = 0
        } finally {
            if (candidate != 0) GL.glDeleteProgram(candidate)
            GL.glDeleteShader(vert); if (frag != 0) GL.glDeleteShader(frag)
        }
    }

    fun draw(cursor: RemoteCursorGeometry.Target, width: Int, height: Int) {
        if (failed) return
        try {
            if (program == 0) initialize()
            val scale = (minOf(cursor.viewport.width, cursor.viewport.height) / 720f).coerceIn(0.7f, 3f)
            GL.glViewport(0, 0, width, height)
            GL.glEnable(GL.GL_SCISSOR_TEST)
            val vp = cursor.viewport
            GL.glScissor(vp.x, vp.y, vp.width, vp.height)
            GL.glUseProgram(program)
            GL.glUniform4f(transform, 2f * cursor.x / width - 1f, 1f - 2f * cursor.y / height,
                2f * scale / width, -2f * scale / height)
            GL.glEnableVertexAttribArray(position)
            try {
                GL.glUniform4f(color, .03f, .03f, .03f, 1f)
                outline.position(0); GL.glVertexAttribPointer(position, 2, GL.GL_FLOAT, false, 0, outline)
                GL.glDrawArrays(GL.GL_TRIANGLES, 0, outline.capacity() / 2)
                GL.glUniform4f(color, 1f, 1f, 1f, 1f)
                fill.position(0); GL.glVertexAttribPointer(position, 2, GL.GL_FLOAT, false, 0, fill)
                GL.glDrawArrays(GL.GL_TRIANGLES, 0, fill.capacity() / 2)
            } finally {
                GL.glDisableVertexAttribArray(position); GL.glDisable(GL.GL_SCISSOR_TEST)
            }
        } catch (e: RuntimeException) {
            GL.glDisable(GL.GL_SCISSOR_TEST)
            failed = true
            SunshineLogManager.log("CURSOR_WARN", "Remote cursor unavailable: " + e.javaClass.simpleName)
        }
    }

    fun release() {
        if (program != 0) GL.glDeleteProgram(program)
        program = 0; failed = false
    }
}
