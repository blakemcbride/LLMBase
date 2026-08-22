package services.llmbase

import org.kissweb.json.JSONObject
import org.kissweb.database.Connection
import org.kissweb.restServer.ProcessServlet
import com.llmbase.agent.AgentOrchestrator
import com.llmbase.llm.LlmNotConfiguredException
import com.llmbase.security.Actor

/**
 * The conversational agent endpoint.  The request's connection is already switched
 * to the caller's tenant schema; permissions are enforced inside the orchestrator
 * and the tool registry.
 */
class Agent {

    /**
     * Handle one chat message.  Required: message.  Optional: conversationId
     * (continue a prior exchange; omit to start a new conversation).  Returns the
     * structured agent response: answer, evidence, assumptions,
     * missing_information, recommended_actions, and conversation_id — send that
     * back as conversationId with the next message.
     */
    void ask(JSONObject injson, JSONObject outjson, Connection db, ProcessServlet servlet) {
        // LLM calls can outlive the container's default async timeout.
        servlet.setTimeout(0)
        try {
            JSONObject response = AgentOrchestrator.handleUserMessage(db,
                    Actor.from(servlet),
                    injson.getString("message"),
                    injson.getLong("conversationId", null))
            outjson.put("response", response)
        } catch (LlmNotConfiguredException e) {
            //  No valid LLM for this tenant: tell the user and let the front end route
            //  to the LLM Settings screen instead of showing a raw error.
            outjson.put("llmSetupRequired", true)
            outjson.put("message", e.getMessage())
        }
    }
}
