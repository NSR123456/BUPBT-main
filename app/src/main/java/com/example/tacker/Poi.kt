package com.example.tacker

data class Poi(
    val id: Long,
    val name: String,
    val description: String?,
    val lat: Double,
    val lon: Double
)
