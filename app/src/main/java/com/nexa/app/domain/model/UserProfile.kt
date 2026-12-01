package com.nexa.app.domain.model

data class UserProfile(
    val nxId: String,
    val fullName: String,
    val phoneNumber: String,
    val email: String? = null,
    val avatarUrl: String? = null,
    val age: Int? = null,
    val dateOfBirth: String? = null,
    val lastAgeUpdatedYear: Int = 0,
    val gender: String? = null,
    val bio: String? = null,
    val publicKeyHex: String,
    val isVerified: Boolean = true,
    val createdAt: Long = System.currentTimeMillis()
)
