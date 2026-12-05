package zmq;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.MatcherAssert.assertThat;

import org.junit.Test;

public class SignalerTest
{
    @Test(timeout = 10000)
    public void testRepeatedSendsCoalesceUntilSignalIsReceived() throws Exception
    {
        Ctx ctx = ZMQ.init(0);
        Signaler signaler = new Signaler(ctx, 0, ctx.errno());
        try {
            signaler.send();
            for (int i = 0; i < 100_000; i++) {
                signaler.send();
            }

            assertThat(signaler.waitEvent(0), is(true));
            signaler.recv();
            assertThat(signaler.waitEvent(0), is(false));
        }
        finally {
            try {
                signaler.close();
            }
            finally {
                ZMQ.term(ctx);
            }
        }
    }
}
