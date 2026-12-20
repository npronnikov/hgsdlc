package ru.hgd.sdlc.application.shared.secret;

/** Shared store for integration secrets. Mutations participate in the owner's transaction. */
public interface SecretStorePort {
    /** Stores a new value and returns an opaque reference. */
    String store(byte[] value);

    /**
     * Resolves the reference at the point of use.
     * @throws SecretNotFoundException if the referenced entry no longer exists
     * @throws SecretUnavailableException if the value cannot be decoded
     */
    byte[] resolve(String reference);

    /** Removes the referenced entry. Repeating deletion of an absent entry is safe. */
    void delete(String reference);
}
