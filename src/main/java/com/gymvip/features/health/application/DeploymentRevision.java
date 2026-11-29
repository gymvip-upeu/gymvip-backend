package com.gymvip.features.health.application;

import java.util.Map;

/** The provider identifies the running deployment; manual values are fallback only. */
public final class DeploymentRevision {
    private DeploymentRevision() {}
    public static String resolve(Map<String,String> environment) {
        for (String key : new String[]{"RENDER_GIT_COMMIT","GITHUB_SHA","APP_GIT_COMMIT"}) {
            String value=environment.get(key);
            if(value!=null && value.trim().matches("[0-9a-fA-F]{7,40}")) return value.trim().toLowerCase(java.util.Locale.ROOT);
        }
        return "unknown";
    }
}
