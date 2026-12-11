package com.github.tvbox.osc.core.resource;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class LoaderDependencyContractTest {
    @Test public void apiConfigUsesApplicationResourcesInsteadOfActivitySingleton() throws Exception {
        String api = read("src/main/java/com/github/tvbox/osc/api/ApiConfig.java");
        assertFalse(api.contains("com.github.tvbox.osc.ui.activity.HomeActivity"));
        assertFalse(api.contains("HomeActivity.getRes()"));
        assertTrue(api.contains("App.getInstance().getString(R.string.app_source)"));
        assertFalse(api.contains("activity.getString(R.string.app_source)"));
    }

    @Test public void quickJsAndWebViewSniffingStayRemoved() {
        for (String removed : new String[]{
                "src/main/java/com/github/catvod/crawler/JsLoader.java",
                "src/main/java/com/github/tvbox/osc/util/js/JsSpider.java",
                "src/main/java/com/github/tvbox/osc/util/js/SpiderJS.java",
                "src/main/java/com/github/tvbox/osc/util/XWalkUtils.java"}) {
            assertFalse("removed runtime must stay absent: " + removed,
                    new File(removed).exists() || new File("app", removed).exists());
        }
    }

    private static String read(String relative) throws Exception {
        File file = new File(relative);
        if (!file.isFile()) file = new File("app", relative);
        assertTrue(file.isFile());
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }
}
