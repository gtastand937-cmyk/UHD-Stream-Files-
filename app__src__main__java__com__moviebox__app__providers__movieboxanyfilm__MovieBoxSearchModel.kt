package com.moviebox.app.providers.movieboxanyfilm

data class MovieSubject(
    val id: String,
    val name: String,
    val poster: String,
    val isTvShow: Boolean = false,
    val rating: String? = null,
    val year: String? = null
)
