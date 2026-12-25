package com.yourname.xiaocan.util

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object LogBuffer {
    private const val MAX = 200
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs.asStateFlow()

    fun log(msg: String) {
        val line = "[${fmt.format(Date())}] $msg"
        val cur = _logs.value.toMutableList()
        cur.add(line)
        _logs.value = if (cur.size > MAX) cur.takeLast(MAX) else cur
    }

    fun clear() { _logs.value = emptyList() }
}
