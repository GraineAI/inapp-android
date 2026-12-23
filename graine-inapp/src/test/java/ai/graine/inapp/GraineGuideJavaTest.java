package ai.graine.inapp;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Rect;
import android.view.View;
import kotlin.Unit;
import org.junit.After;
import org.junit.Test;

/**
 * The page guide as a Java app writes it (contract page-guide/1 §10.2, §10.7):
 * a mark of its own through the builder, a view marked with and without more
 * to say, the veto both ways, the router and the step-aside hook. This file
 * COMPILING is half the test.
 */
public class GraineGuideJavaTest {
    @After public void done() {
        GraineGuide.beforeAction(null);
        GraineGuide.onNavigate(null);
        GraineGuide.setOnStepAside(null);
    }

    @Test public void aJavaAppMarksRegistersAndSaysItsSay() {
        final int[] taps = {0};
        GraineGuideTarget.Builder b = GraineGuideTarget.builder("Continue");
        b.setRole(GraineGuideRole.BUTTON);
        b.setDescription("Goes to payment");
        b.setBounds(() -> new Rect(0, 0, 100, 40));
        b.setOnTap(() -> { taps[0]++; return Unit.INSTANCE; });
        b.setScrollBy((distance, done) -> { done.invoke(distance / 2); return Unit.INSTANCE; });
        GraineGuideTarget target = b.build();
        assertEquals("Continue", target.getName());
        target.getOnTap().invoke();
        assertEquals(1, taps[0]);
        float[] went = new float[1];
        target.getScrollBy().invoke(100f, w -> { went[0] = w; return Unit.INSTANCE; });
        assertEquals(50f, went[0], 0f);

        GraineGuideMark mark = GraineGuide.register(target);
        assertTrue(mark.getRef().startsWith("e"));
        mark.update(target.toBuilder().build());

        View view = new View(null);
        GraineGuideMark plain = GraineGuide.mark(view, "Balance");
        GraineGuideMark said = GraineGuide.mark(view, "Balance", builder -> { builder.setReadable(true); return Unit.INSTANCE; });
        assertEquals(plain.getRef(), said.getRef());
        GraineGuide.keepPrivate(view);
        GraineGuide.keepPrivate(view, false);

        GraineGuide.beforeAction(action -> !"page_fill".equals(action.getName()));
        GraineGuide.beforeActionDeferred((action, answer) -> { answer.invoke(true); return Unit.INSTANCE; });
        GraineGuide.onNavigate(route -> route.startsWith("/"));
        GraineGuide.setOnStepAside(() -> Unit.INSTANCE);
        assertTrue(GraineGuide.getOnStepAside() != null);

        mark.remove();
        plain.remove();
    }
}
