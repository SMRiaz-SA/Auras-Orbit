package com.auras.orbit.help;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import org.junit.Test;

public final class HelpManualCatalogTest {
    private static final String CATALOG_CLASS = "com.auras.orbit.help.HelpManualCatalog";

    @Test
    public void allIncludesOfflineAndroidHelpTopics() throws Exception {
        List<?> articles = catalogArticles("all");

        assertFalse("the bundled Android manual has articles", articles.isEmpty());
        assertTrue("the manual includes the agreed TV Home remote guidance",
                containsTitle(articles, "TV remote and Home posters"));
    }

    @Test
    public void searchFindsHomePosterGuidanceInItsStepsAndKeywords() throws Exception {
        List<?> articles = catalogSearch("  HoLd SeLeCt  ");

        assertTrue("search includes the article that explains holding Select",
                containsTitle(articles, "TV remote and Home posters"));
        assertTrue("search includes the plus cue even when it is not in the title",
                containsTitle(catalogSearch("plus"), "TV remote and Home posters"));
        assertTrue("search includes the save action label",
                containsTitle(catalogSearch("save & organize"), "TV remote and Home posters"));
    }

    @Test
    public void searchMatchesArticleRecoveryGuidance() throws Exception {
        assertTrue("a recovery phrase is discoverable from the manual",
                containsTitle(catalogSearch("clear the search and type a shorter title"),
                        "Search installed providers"));
        assertFalse("a nonsense query has no matching help articles",
                catalogSearch("zz-no-help-topic-zz").size() > 0);
    }

    private static List<?> catalogArticles(String methodName) throws Exception {
        return invokeList(methodName, new Class<?>[0]);
    }

    private static List<?> catalogSearch(String query) throws Exception {
        return invokeList("search", new Class<?>[] { String.class }, query);
    }

    private static List<?> invokeList(String methodName, Class<?>[] parameterTypes,
            Object... arguments) throws Exception {
        Class<?> catalog;
        try {
            catalog = Class.forName(CATALOG_CLASS);
        } catch (ClassNotFoundException missing) {
            fail("the bundled Android HelpManualCatalog should provide searchable articles");
            return java.util.Collections.emptyList();
        }
        Method method = catalog.getMethod(methodName, parameterTypes);
        Object result;
        try {
            result = method.invoke(null, arguments);
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw failure;
        }
        assertTrue("the catalog returns a list", result instanceof List<?>);
        return (List<?>) result;
    }

    private static boolean containsTitle(List<?> articles, String expectedTitle) throws Exception {
        for (Object article : articles) {
            Object title = article.getClass().getMethod("getTitle").invoke(article);
            if (expectedTitle.equals(title)) return true;
        }
        return false;
    }
}
