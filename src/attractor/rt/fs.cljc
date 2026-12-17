(ns attractor.rt.fs
  "File system front. No portable implementation exists, so only the
   dialects with a host implementation are supported.

   stat returns nil for a missing path, else {:name :size :dir? :mtime-ns};
   :mtime-ns is an integer count of epoch nanoseconds. ls returns a vector
   of entry names. spit takes :append true to append instead of replace."
  (:refer-clojure :exclude [slurp spit])
  (:require #?(:lg [attractor.rt.impl.lg.fs :as impl])))

(def implementation impl/id)

(defn ls-tree
  "Sorted relative paths of every file under dir, recursively."
  [dir]
  (impl/ls-tree dir))

(defn slurp
  "Contents of the file at path as a string."
  [path]
  (impl/slurp path))

(defn spit
  "Writes s to path, replacing it; (spit path s :append true) appends."
  [path s & opts]
  (apply impl/spit path s opts))

(defn exists? [path] (impl/exists? path))
(defn mkdirs "Creates dir and its missing parents." [dir] (impl/mkdirs dir))
(defn delete [path] (impl/delete path))
(defn rename [from to] (impl/rename from to))
(defn ls "Vector of the names in dir." [dir] (impl/ls dir))
(defn canonical-path [path] (impl/canonical-path path))
(defn temp-dir [] (impl/temp-dir))

(defn stat
  "nil for a missing path, else {:name :size :dir? :mtime-ns}."
  [path]
  (impl/stat path))

(defn os-name [] (impl/os-name))
(defn arch [] (impl/arch))
(defn hostname [] (impl/hostname))
