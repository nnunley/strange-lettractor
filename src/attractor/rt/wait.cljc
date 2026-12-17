(ns attractor.rt.wait
  "Waiting front: timed deref and channels. No portable implementation
   exists yet, so only dialects with a host implementation are supported.

   (deref ref timeout-ms default) blocks up to timeout-ms for ref and
   returns default on timeout; it ignores the caller's cancellation, so a
   cancelled caller still waits the full timeout (Scope contract item 5).
   Channels: (chan) is unbuffered, (chan n) buffers n values. offer! puts
   without blocking and returns false when the value was not accepted; poll!
   takes without blocking and returns nil when nothing is ready. (alts! chs)
   waits for the first channel with a value and returns [value channel]; a
   channel from (timeout ms) closes after ms, so it yields [nil that-channel].
   A cancelled caller's alts! returns nil at once. close! closes a channel.
   (put!! ch v) and (take!! ch) block until the channel accepts or yields a
   value: put!! returns true, or false when ch is closed; take!! returns nil
   once ch is closed and drained. Unlike alts!, a blocked put!! or take!! of a
   cancelled caller throws Cancelled (catch :cancelled or :all). On let-go the
   parking take outside a go block behaves identically, so both map to take!!."
  (:refer-clojure :exclude [deref chan close!])
  (:require #?(:lg [attractor.rt.impl.lg.wait :as impl])))

(def implementation impl/id)

(defn deref
  "ref's value, or default after timeout-ms; ignores the caller's
   cancellation."
  [ref timeout-ms default]
  (impl/deref ref timeout-ms default))

(defn chan
  "An unbuffered channel, or one buffering n values."
  ([] (impl/chan))
  ([n] (impl/chan n)))

(defn offer!
  "Puts v on ch without blocking; false when ch did not accept it."
  [ch v]
  (impl/offer! ch v))

(defn poll!
  "Takes a value from ch without blocking; nil when none is ready."
  [ch]
  (impl/poll! ch))

(defn put!!
  "Blocks until ch accepts v; true, or false when ch is closed. Throws
   Cancelled if the caller is cancelled while blocked."
  [ch v]
  (impl/put!! ch v))

(defn take!!
  "Blocks until ch yields a value; nil once ch is closed and drained. Throws
   Cancelled if the caller is cancelled while blocked."
  [ch]
  (impl/take!! ch))

(defn alts!
  "[value channel] for the first of chs to yield; nil at once when the
   caller is cancelled."
  [chs]
  (impl/alts! chs))

(defn timeout
  "A channel that closes after ms milliseconds."
  [ms]
  (impl/timeout ms))

(defn close!
  "Closes ch."
  [ch]
  (impl/close! ch))
