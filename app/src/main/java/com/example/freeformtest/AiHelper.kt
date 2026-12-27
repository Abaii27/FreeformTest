package com.example.freeformtest

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** Panggilan Gemini/Groq. Semua fungsi dipanggil dari thread latar. */
object AiHelper {
    const val GEMINI_MODEL = "gemini-3.5-flash-lite"
    const val GROQ_MODEL = "openai/gpt-oss-120b"
    private const val SYSTEM = "Jawab singkat dalam bahasa pengguna. Kalau ditanya lokasi item atau fitur game " +
        "(mis. Genshin Impact), jelaskan singkat lalu beri URL https lengkap ke peta interaktif atau wiki resmi/tepercaya."

    private val client = OkHttpClient.Builder().callTimeout(45, TimeUnit.SECONDS).build()
    private val json = "application/json".toMediaType()

    private class Http(val code: Int) : Exception("HTTP $code")

    private fun post(url: String, header: String, key: String, body: JSONObject): JSONObject {
        val request = Request.Builder().url(url).header(header, key).post(body.toString().toRequestBody(json)).build()
        client.newCall(request).execute().use {
            if (!it.isSuccessful) throw Http(it.code)
            return JSONObject(it.body!!.string())
        }
    }

    private fun gemini(key: String, prompt: String, image: String?): String {
        val parts = JSONArray().put(JSONObject().put("text", prompt))
        if (image != null) parts.put(
            JSONObject().put("inline_data", JSONObject().put("mime_type", "image/jpeg").put("data", image))
        )
        val body = JSONObject()
            .put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", SYSTEM))))
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
        val reply = post(
            "https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent",
            "x-goog-api-key", key, body
        )
        val out = reply.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return (0 until out.length()).joinToString("") { out.getJSONObject(it).optString("text") }
    }

    private fun groq(key: String, prompt: String): String {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SYSTEM))
            .put(JSONObject().put("role", "user").put("content", prompt))
        val reply = post(
            "https://api.groq.com/openai/v1/chat/completions", "Authorization", "Bearer $key",
            JSONObject().put("model", GROQ_MODEL).put("messages", messages)
        )
        return reply.getJSONArray("choices").getJSONObject(0).getJSONObject("message").getString("content")
    }

    fun ask(context: Context, useGroq: Boolean, prompt: String, image: String?): String {
        val geminiKey = context.prefs().getString("gemini_key", "").orEmpty()
        val groqKey = context.prefs().getString("groq_key", "").orEmpty()
        return try {
            if (useGroq) {
                if (groqKey.isEmpty()) "Isi Groq API Key di Pengaturan dulu." else groq(groqKey, prompt)
            } else if (geminiKey.isEmpty()) {
                "Isi Gemini API Key di Pengaturan dulu."
            } else try {
                gemini(geminiKey, prompt, image)
            } catch (e: Http) {
                // kena batas kuota pada pesan teks: alihkan ke Groq
                if (e.code != 429 || image != null || groqKey.isEmpty()) throw e
                "(Gemini penuh, dijawab Groq)\n" + groq(groqKey, prompt)
            }
        } catch (e: Exception) {
            "Gagal: ${e.message}"
        }
    }
}
