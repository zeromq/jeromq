package zmq;

import org.junit.Test;

public class SignalerCloseTest
{
    //  Mailbox.send queues the command, then signals. The receiver may take the command
    //  and close the mailbox in between, so the signal must not fail.
    @Test(timeout = 5000)
    public void testSendAfterClose() throws Exception
    {
        Ctx ctx = ZMQ.init(0);
        try {
            Signaler signaler = new Signaler(ctx, 0, ctx.errno());
            signaler.send();
            signaler.close();
            signaler.send();
        }
        finally {
            ZMQ.term(ctx);
        }
    }
}
