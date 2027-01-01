package com.mylocal.plugins;

import android.content.Context;
import com.mylocal.mcp.*;

import org.json.JSONObject;

import java.util.List;

public class McpManagerBridge implements McpBridge {
    private final McpManager mgr;

    public McpManagerBridge(Context ctx) {
        this.mgr = McpManager.get(ctx.getApplicationContext());
    }

    @Override public List<McpModels.ToolInfo> getConnectedTools() { return mgr.getAllConnectedTools(); }

    @Override public McpModels.ToolResult callTool(String serverId, String toolName, JSONObject args) {
        return mgr.callToolArgsSync(serverId, toolName, args);
    }

    @Override public List<McpServerConfig> listServers() { return mgr.listServers(); }
    @Override public McpServerConfig saveServer(McpServerConfig cfg) { return mgr.saveServer(cfg); }
    @Override public void prewarm() { mgr.prewarmAsync(); }
}
