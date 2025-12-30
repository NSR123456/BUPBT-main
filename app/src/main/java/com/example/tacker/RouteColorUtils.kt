package com.example.tacker

import android.graphics.Color

object RouteColorUtils {

    // Highly visible colors for light map backgrounds
    private val goodColors = listOf(
        Color.parseColor("#E53935"), // red
        Color.parseColor("#1E88E5"), // blue
        Color.parseColor("#43A047"), // green
        Color.parseColor("#FB8C00"), // orange
        Color.parseColor("#8E24AA"), // purple
        Color.parseColor("#00897B"), // teal
        Color.parseColor("#6D4C41"), // brown
        Color.parseColor("#3949AB")  // indigo
    )

    private var index = 0

    fun nextColor(): Int {
        val color = goodColors[index % goodColors.size]
        index++
        return color
    }

    fun reset() {
        index = 0
    }
}
