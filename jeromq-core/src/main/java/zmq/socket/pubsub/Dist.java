package zmq.socket.pubsub;

import java.util.ArrayList;
import java.util.List;

import zmq.Msg;
import zmq.pipe.Pipe;

public class Dist
{
    //  List of outbound pipes.
    private final List<Pipe> pipes;

    //  Number of all the pipes to send the next message to.
    private int matching;

    //  Number of active pipes. All the active pipes are located at the
    //  beginning of the pipes array. These are the pipes the messages
    //  can be sent to at the moment.
    private int active;

    //  Number of pipes eligible for sending messages to. This includes all
    //  the active pipes plus all the pipes that we can in theory send
    //  messages to (the HWM is not yet reached), but sending a message
    //  to them would result in partial message being delivered, ie. message
    //  with initial parts missing.
    private int eligible;

    //  True if last we are in the middle of a multipart message.
    private boolean more;

    public Dist()
    {
        matching = 0;
        active = 0;
        eligible = 0;
        more = false;
        pipes = new ArrayList<>();
    }

    //  Keep both reverse indices in sync when moving a partition boundary.
    private void swap(int i, int j)
    {
        if (i == j) {
            return;
        }
        Pipe left = pipes.get(i);
        Pipe right = pipes.get(j);
        pipes.set(i, right);
        pipes.set(j, left);
        right.setDistIndex(i);
        left.setDistIndex(j);
    }

    private int indexOf(Pipe pipe)
    {
        int idx = pipe.getDistIndex();
        return idx >= 0 && idx < pipes.size() && pipes.get(idx) == pipe ? idx : -1;
    }

    //  Adds the pipe to the distributor object.
    public void attach(Pipe pipe)
    {
        if (pipe.getDistIndex() != -1) {
            throw new IllegalStateException("Pipe already attached to a distributor");
        }
        int last = pipes.size();
        pipes.add(pipe);
        pipe.setDistIndex(last);

        //  If we are in the middle of sending a message, we'll add new pipe
        //  into the list of eligible pipes. Otherwise we add it to the list
        //  of active pipes.
        if (more) {
            swap(eligible, last);
        }
        else {
            swap(active, last);
            active++;
        }
        eligible++;
    }

    //  Mark the pipe as matching. Subsequent call to sendToMatching
    //  will send message also to this pipe.
    public void match(Pipe pipe)
    {
        int idx = indexOf(pipe);
        //  If pipe is already matching do nothing.
        if (idx < matching) {
            return;
        }

        //  If the pipe isn't eligible, ignore it.
        if (idx >= eligible) {
            return;
        }

        //  Mark the pipe as matching.
        swap(idx, matching);
        matching++;
    }

    //  Mark all pipes as non-matching.
    public void unmatch()
    {
        matching = 0;
    }

    //  Move a pipe past each partition it belongs to and return its new position.
    private int deactivate(int idx)
    {
        if (idx < matching) {
            matching--;
            swap(idx, matching);
            idx = matching;
        }
        if (idx < active) {
            active--;
            swap(idx, active);
            idx = active;
        }
        if (idx < eligible) {
            eligible--;
            swap(idx, eligible);
            idx = eligible;
        }
        return idx;
    }

    public void terminated(Pipe pipe)
    {
        int idx = indexOf(pipe);
        if (idx < 0) {
            return;
        }
        idx = deactivate(idx);
        //  Remove from the end so no other indices shift.
        int last = pipes.size() - 1;
        swap(idx, last);
        pipes.remove(last);
        pipe.setDistIndex(-1);
    }

    //  Activates pipe that have previously reached high watermark.
    public void activated(Pipe pipe)
    {
        //  Move the pipe from passive to eligible state.
        int idx = indexOf(pipe);
        if (idx < eligible) {
            return;
        }
        swap(idx, eligible);
        eligible++;

        //  If there's no message being sent at the moment, move it to
        //  the active state.
        if (!more) {
            swap(eligible - 1, active);
            active++;
        }
    }

    //  Send the message to all the outbound pipes.
    public boolean sendToAll(Msg msg)
    {
        matching = active;
        return sendToMatching(msg);
    }

    //  Send the message to the matching outbound pipes.
    public boolean sendToMatching(Msg msg)
    {
        //  Is this end of a multipart message?
        boolean msgMore = msg.hasMore();

        //  Push the message to matching pipes.
        distribute(msg);

        //  If multipart message is fully sent, activate all the eligible pipes.
        if (!msgMore) {
            active = eligible;
        }

        more = msgMore;

        return true;
    }

    //  Put the message to all active pipes.
    private void distribute(Msg msg)
    {
        //  If there are no matching pipes available, simply drop the message.
        if (matching == 0) {
            return;
        }

        // TODO isVsm

        //  Push copy of the message to each matching pipe.
        for (int idx = 0; idx < matching; ++idx) {
            if (!write(pipes.get(idx), msg)) {
                --idx; //  Retry last write because index will have been swapped
            }
        }
    }

    public boolean hasOut()
    {
        return true;
    }

    //  Write the message to the pipe. Make the pipe inactive if writing
    //  fails. In such a case false is returned.
    private boolean write(Pipe pipe, Msg msg)
    {
        if (!pipe.write(msg)) {
            deactivate(pipe.getDistIndex());
            return false;
        }
        if (!msg.hasMore()) {
            pipe.flush();
        }
        return true;
    }

    public boolean checkHwm()
    {
        for (int idx = 0; idx < matching; ++idx) {
            if (!pipes.get(idx).checkHwm()) {
                return false;
            }
        }
        return true;
    }

    int active()
    {
        return active;
    }

    int eligible()
    {
        return eligible;
    }

    int matching()
    {
        return matching;
    }
}
