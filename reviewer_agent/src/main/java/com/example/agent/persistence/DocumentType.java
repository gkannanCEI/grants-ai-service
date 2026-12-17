package com.example.agent.persistence;

/**
 * The kind of document being uploaded, as chosen by the consuming UI.
 * Stored as text in {@code indexed_document.document_type}; the database also
 * enforces this exact set with a CHECK constraint (see migration V4).
 */
public enum DocumentType {
    BRD,
    IMPLEMENTATION_PLAN,
    POLICY_MANUAL,
    REGULATION,
    OTHER
}
