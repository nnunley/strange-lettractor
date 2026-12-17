(ns attractor.rt.net
  "TCP and bencode framing front. The TCP half has no portable
   implementation, so only dialects with a host implementation are
   supported; bencode is plain Clojure in attractor.rt.impl.portable.bencode
   on every dialect, over this front's connections.

   (listen host port) binds a listener; port 0 asks the OS, and local-port
   (or local-address, {:host :port}) reads the bound port back. accept
   blocks for the next connection and throws once the listener is closed.
   dial connects (3 s connect timeout on let-go) and throws when refused.
   read! returns a byte array of at most n bytes, or nil at end of input.
   write! takes a byte array or a string (written as its UTF-8 bytes).
   close! closes a listener or a connection; closing a connection makes a
   read! blocked on it in another thread return or throw.

   Cancellation: reads do not observe the current scope. A read! blocked
   in a task keeps blocking when its scope is closed, and close! on that
   scope waits for it (up to its timeout); closing the connection ends it.

   bencode-write! sends one value in a single write. bencode-read! returns
   the next value, or nil at end of input; with timeout-ms it throws
   \"bencode/read! timeout after <n>ms\" when the whole value has not arrived
   in time. A value partly read when the timeout fires is dropped, as with
   let-go's native decoder, so the stream may no longer be at a value
   boundary; bytes that arrive later are read next. The timeout leaves the
   native read pending as a task of the scope current at the read, so
   close! on that scope blocks until the connection is closed or bytes
   arrive. Rule: after a timed-out read, close the connection; the pending
   native read stays tied to the scope until then. Input that
   ends inside a value's string bytes throws \"bencode/read!: unexpected EOF\"; ending
   anywhere else in a value reads as nil, as let-go's native decoder did.
   See attractor.rt.impl.portable.bencode for the value mapping."
  (:refer-clojure :exclude [read! write! close!])
  (:require [attractor.rt.impl.portable.bencode :as bencode]
            #?(:lg [attractor.rt.impl.lg.net :as impl])))

(def implementation impl/id)

(defn listen
  "A listener bound to host and port (0: any free port)."
  [host port]
  (impl/listen host port))

(defn local-address
  "{:host :port} the listener is bound to."
  [listener]
  (impl/local-address listener))

(defn local-port
  "The port the listener is bound to."
  [listener]
  (:port (local-address listener)))

(defn accept
  "The next connection to listener; throws once it is closed."
  [listener]
  (impl/accept listener))

(defn dial
  "A connection to host and port; throws when refused."
  [host port]
  (impl/dial host port))

(defn read!
  "A byte array of at most n bytes from conn, or nil at end of input. Blocks
   until bytes arrive or conn is closed; scope cancellation does not stop it."
  [conn n]
  (impl/read! conn n))

(defn write!
  "Writes a byte array, or a string as its UTF-8 bytes, to conn."
  [conn bytes-or-string]
  (impl/write! conn bytes-or-string))

(defn close!
  "Closes a listener or a connection."
  [x]
  (impl/close! x))

(defn bencode-read!
  "The next bencoded value from conn, or nil at end of input; with
   timeout-ms, throws when it has not arrived in time. After a timeout,
   close conn: the pending native read stays tied to the current scope
   until then (see the namespace docstring)."
  ([conn] (bencode-read! conn nil))
  ([conn timeout-ms]
   (bencode/read-message (impl/byte-source conn timeout-ms))))

(defn bencode-write!
  "Writes value to conn, bencoded, in one write."
  [conn value]
  (impl/write-message! conn (bencode/encode value)))
