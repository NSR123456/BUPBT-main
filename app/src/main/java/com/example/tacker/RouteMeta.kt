package com.example.tacker

data class RouteMeta(
    val name: String,
    val file: String,
    val distanceKm: Double,
    val busNames: List<String>,
    val busTimes: List<String>,
    val aliases: List<String> = emptyList(),
    val live: Boolean = false
)
