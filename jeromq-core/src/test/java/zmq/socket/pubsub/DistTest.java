package zmq.socket.pubsub;

import org.junit.Before;
import org.junit.Test;

import zmq.Msg;
import zmq.ZObject;
import zmq.pipe.Pipe;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public class DistTest
{
    private Dist dist;
    private Pipe first;
    private Pipe second;

    private static final class Parent extends ZObject
    {
        Parent()
        {
            super(null, 0);
        }
    }

    @Before
    public void setup()
    {
        dist = new Dist();
        Pipe[] pipes = Pipe.pair(new ZObject[] {new Parent(), new Parent()}, new int[] {0, 1}, new boolean[2]);
        first = pipes[0];
        second = pipes[1];
        assertThat(dist.eligible(), is(0));
        assertThat(dist.active(), is(0));

        dist.attach(first);
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));
    }

    @Test
    public void testActivatedWhileActive()
    {
        // check that there is no modification when activating a pipe straight away
        dist.activated(first);
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));

        // check re-entrance: no modification
        dist.activated(first);
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));
    }

    @Test
    public void testAttachedWhenSendingMultipartMessage()
    {
        Msg msg = new Msg();
        msg.setFlags(Msg.MORE);
        dist.sendToAll(msg);
        // no change in eligible/active states
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));

        dist.attach(second);
        assertThat(dist.eligible(), is(2));
        // active should not have changed, as we are in the middle a sending a multi-part message
        assertThat(dist.active(), is(1));

        // no change in eligible/active states
        dist.activated(second);
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(1));

        dist.sendToAll(new Msg());
        // end of multi-part message
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(2));
    }

    @Test
    public void testAttachedWhenSendingNoMoreMessage()
    {
        Msg msg = new Msg();
        dist.sendToAll(msg);
        // no change in eligible/active states
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));

        dist.attach(second);
        assertThat(dist.eligible(), is(2));
        // active should have changed, as we are NOT in the middle a sending a multi-part message
        assertThat(dist.active(), is(2));

        dist.sendToAll(msg);
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(2));

        // no change in eligible/active states
        dist.activated(second);
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(2));
    }

    @Test
    public void testActivatedAfterReachingHWM()
    {
        dist.attach(second);
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(2));

        // simulate HWM
        second.write(new Msg());

        // mark the pipe as not active and not eligible
        dist.sendToAll(new Msg());

        // now, second pipe has been put out of the active and eligible ones
        assertThat(dist.eligible(), is(1));
        assertThat(dist.active(), is(1));

        // reactivate pipe having reached HWM
        dist.activated(second);
        assertThat(dist.eligible(), is(2));
        assertThat(dist.active(), is(2));
    }

    @Test
    public void testMatch()
    {
        dist.attach(second);
        assertThat(dist.matching(), is(0));

        // simulate HWM
        second.write(new Msg());

        // mark the pipe as not active and not eligible
        dist.sendToAll(new Msg());

        dist.match(first);
        assertThat(dist.matching(), is(1));

        dist.match(second);
        // second pipe is not a matching one
        assertThat(dist.matching(), is(1));
    }

    @Test
    public void testOverlappingMatchesAfterSwaps()
    {
        Pipe[][] pairs = new Pipe[100][];
        for (int i = 0; i < pairs.length; i++) {
            pairs[i] = Pipe.pair(new ZObject[] {new Parent(), new Parent()}, new int[2], new boolean[2]);
            dist.attach(pairs[i][0]);
        }
        //  Overlapping prefixes can select the same pipe more than once.
        for (int i = pairs.length - 1; i >= 0; i--) {
            dist.match(pairs[i][0]);
        }
        for (Pipe[] pair : pairs) {
            dist.match(pair[0]);
        }
        assertThat(dist.matching(), is(pairs.length));
        Msg msg = new Msg();
        dist.sendToMatching(msg);
        dist.unmatch();
        for (Pipe[] pair : pairs) {
            assertSame(msg, pair[1].read());
            assertNull(pair[1].read());
        }
        assertNull(second.read());
    }

    @Test
    public void testTerminationAndAttachBetweenFrames()
    {
        Pipe[] late = Pipe.pair(new ZObject[] {new Parent(), new Parent()}, new int[2], new boolean[2]);
        dist.attach(second);
        dist.match(second);
        dist.match(first);
        Msg head = new Msg();
        head.setFlags(Msg.MORE);
        dist.sendToMatching(head);
        dist.attach(late[0]);
        dist.terminated(second);

        assertThat(dist.matching(), is(1));
        assertThat(dist.active(), is(1));
        assertThat(dist.eligible(), is(2));
        Msg tail = new Msg();
        dist.sendToMatching(tail);
        dist.unmatch();
        dist.match(late[0]);
        Msg next = new Msg();
        dist.sendToMatching(next);
        assertSame(head, second.read());
        assertSame(tail, second.read());
        assertNull(second.read());
        assertSame(next, late[1].read());
        assertNull(late[1].read());
    }

    @Test
    public void testRemovingInactivePipeKeepsMovedPipeReachable()
    {
        Pipe other = Pipe.pair(new ZObject[] {new Parent(), new Parent()}, new int[] {1, 0}, new boolean[2])[0];
        dist.attach(second);
        dist.attach(other);
        second.write(new Msg());
        other.write(new Msg());
        dist.sendToAll(new Msg());
        dist.unmatch();
        assertThat(dist.eligible(), is(1));

        //  The first failed write displaced the last pipe into the middle.
        dist.terminated(other);
        dist.activated(second);
        dist.match(second);
        dist.match(first);
        assertThat(dist.matching(), is(2));
        dist.attach(other);
        dist.match(other);
        assertThat(dist.matching(), is(3));
    }
}
