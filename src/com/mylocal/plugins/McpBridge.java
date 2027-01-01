package com.mylocal.plugins;

import com.mylocal.mcp.McpModels;
import com.mylocal.mcp.McpServerConfig;

import org.json.JSONObject;

import java.util.List;

/** Abstraction over McpManager so skill/plugin logic can be tested on the JVM and swapped cleanly. */
public interface McpBridge {
    List<McpModels.ToolInfo> getConnectedTools();
    McpModels.ToolResult callTool(String serverId, String toolName, JSONObject args);
    List<McpServerConfig> listServers();
    McpServerConfig saveServer(McpServerConfig cfg);
    void prewarm();
}
