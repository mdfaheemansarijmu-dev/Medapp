package com.example

import com.google.firebase.auth.FirebaseAuth
import java.security.MessageDigest

object AccountScope {
    fun uid(): String? = FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid

    fun storage(base: String, owner: String? = uid()): String {
        if (owner == null) return "${base}_guest"
        val digest = MessageDigest.getInstance("SHA-256").digest(owner.toByteArray(Charsets.UTF_8))
        return base + "_" + digest.joinToString("") { "%02x".format(it) }
    }

    fun database() = storage("acuity_planner_db")
}
