package com.llmbase.security;

/**
 * Thrown when an actor lacks a required permission.  The message is safe to show to
 * the user.
 */
public class PermissionException extends Exception {

    public PermissionException(String permission) {
        super("Permission denied (" + permission + ")");
    }
}
