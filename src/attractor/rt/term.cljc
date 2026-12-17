(ns attractor.rt.term
  "Terminal front. No portable implementation exists, so only dialects with
   a host implementation are supported. tiny-tui keeps using let-go's term
   namespace directly on let-go.

   (tty? handle) is true when the handle (*in*, *out*) is a terminal. size
   is [cols rows] of standard output, or nil when it is not a terminal.
   write puts a string on *out* without a newline; flush flushes *out*."
  (:refer-clojure :exclude [flush])
  (:require #?(:lg [attractor.rt.impl.lg.term :as impl])))

(def implementation impl/id)

(defn tty?
  "True when handle is a terminal."
  [handle]
  (impl/tty? handle))

(defn size
  "[cols rows] of standard output, or nil when it is not a terminal."
  []
  (impl/size))

(defn write
  "Writes s to *out* without a newline."
  [s]
  (impl/write s))

(defn flush
  "Flushes *out*."
  []
  (impl/flush))
