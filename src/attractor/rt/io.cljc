(ns attractor.rt.io
  "Stream and byte-buffer front. No portable implementation exists, so only
   the dialects with a host implementation are supported.

   Streams: (open path mode) with mode :read, :write, :append or :rw returns
   a stream handle for read-bytes, write!, flush and close!. read-bytes
   returns a byte array of at most n bytes, or nil when no bytes are
   available yet (end of file; a growing file can yield more later). It
   never decodes, so a multi-byte UTF-8 character may be split across two
   reads; decode complete text with attractor.rt.text/utf8-string.
   write! takes a byte array or a string (written as its UTF-8 bytes).
   close closes any closeable host value (an HTTP response body, a reader);
   close! closes a stream handle from open. line-seq is the lazy sequence of
   lines of a host reader. read-line reads one line of standard input, nil
   at end of input.

   Byte buffers: (byte-buffer) collects bytes written with buffer-write!;
   buffer-string decodes everything written so far as UTF-8, so a character
   split across writes comes back whole. buffer-read! removes bytes from the
   front of the buffer, which makes a buffer the way to slice a byte array.

   url-encode and url-decode are application/x-www-form-urlencoded
   component coding: a space encodes as +, and + decodes as a space."
  (:refer-clojure :exclude [open read-bytes write! flush close! line-seq read-line])
  (:require #?(:lg [attractor.rt.impl.lg.io :as impl])))

(def implementation impl/id)

(defn open
  "A stream handle on path; mode is :read, :write, :append or :rw."
  [path mode]
  (impl/open path mode))

(defn read-bytes
  "A byte array of at most n bytes from stream, or nil when none are
   available yet."
  [stream n]
  (impl/read-bytes stream n))

(defn write!
  "Writes a byte array, or a string as its UTF-8 bytes, to stream."
  [stream bytes-or-string]
  (impl/write! stream bytes-or-string))

(defn flush
  "Flushes stream (a handle from open, or *out*)."
  [stream]
  (impl/flush stream))

(defn close!
  "Closes a stream handle from open."
  [stream]
  (impl/close! stream))

(defn close
  "Closes any closeable host value, such as an HTTP response body."
  [closeable]
  (impl/close closeable))

(defn line-seq
  "Lazy sequence of the lines of a host reader."
  [reader]
  (impl/line-seq reader))

(defn read-line
  "The next line of standard input without its newline, or nil at end of input."
  []
  (impl/read-line))

(defn byte-buffer
  "An empty, growable byte buffer."
  []
  (impl/byte-buffer))

(defn buffer-write!
  "Appends a byte array, or a string as its UTF-8 bytes, to buffer."
  [buffer bytes-or-string]
  (impl/buffer-write! buffer bytes-or-string))

(defn buffer-read!
  "Removes the next n bytes of buffer and returns them as a byte array (empty
   when n is 0). Throws when fewer than n bytes are available."
  [buffer n]
  (impl/buffer-read! buffer n))

(defn buffer-string
  "Everything written to buffer so far, decoded as UTF-8."
  [buffer]
  (impl/buffer-string buffer))

(defn url-encode
  "Form-urlencoded component encoding of s: a space becomes +."
  [s]
  (impl/url-encode s))

(defn url-decode
  "Form-urlencoded component decoding of s: + becomes a space. Throws on a
   malformed % escape."
  [s]
  (impl/url-decode s))
