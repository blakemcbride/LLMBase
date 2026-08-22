package com.llmbase.tool;

import org.kissweb.database.Connection;

import com.llmbase.security.Actor;

/**
 * Everything a tool execution may draw on: the acting user and the request's
 * (tenant-switched) connection.
 */
public final class ToolContext {

    private final Connection db;
    private final Actor actor;

    public ToolContext(Connection db, Actor actor) {
        this.db = db;
        this.actor = actor;
    }

    public Connection getDb() {
        return db;
    }

    public Actor getActor() {
        return actor;
    }
}
