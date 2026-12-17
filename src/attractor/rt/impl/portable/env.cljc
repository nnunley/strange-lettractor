(ns attractor.rt.impl.portable.env
  "Plain-Clojure bookkeeping for attractor.rt.env: the overlay of variables
   set through the front. Reading and writing the host process environment
   is the dialect's own half.")

(defonce ^:private overlay (atom {}))

(defn record!
  "Records name -> value in the overlay."
  [name value]
  (swap! overlay assoc name value)
  nil)

(defn lookup
  "The overlay's value for name, or nil when it has none."
  [name]
  (get @overlay name))

(defn snapshot
  "The overlay as a map of name to value."
  []
  @overlay)
