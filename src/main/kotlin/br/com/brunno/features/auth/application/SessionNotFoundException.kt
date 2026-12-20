package br.com.brunno.features.auth.application

/** The session does not exist, is not active, or belongs to another user. */
class SessionNotFoundException : RuntimeException("Session not found")
