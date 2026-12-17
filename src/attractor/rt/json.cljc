(ns attractor.rt.json
  "JSON front. No portable implementation exists, so only the dialects with
   a host implementation are supported.

   Contract (pinned by test/conformance/json_test.cljc):
   - (read s) parses the JSON text s. Object keys stay strings; with
     :keywords? true they become keywords at every depth. s must be a
     string, and malformed or empty text throws.
   - Integers read exactly: 12345678901234567890 reads as a big integer.
   - A number with no fractional part reads as an integer, so 1.0 and 1e2
     read as 1 and 100; 1.5 reads as a double.
   - (write x) returns JSON text. Map keys may be strings, keywords (their
     name, with any namespace as ns/name) or other values (their str form);
     string and keyword keys write identically. Keyword and symbol values
     write as strings, nil as null, sequences and sets as arrays.

   let-go specifics, observed and not part of the portable contract: write
   emits object keys sorted, escapes <, > and & as \\u003c, \\u003e and
   \\u0026, writes a whole double such as 1.0 as 1, and writes a big integer
   as a string with an N suffix."
  (:refer-clojure :exclude [read])
  (:require #?(:lg [attractor.rt.impl.lg.json :as impl])))

(def implementation impl/id)

(defn read
  "Parses JSON text; see the namespace docstring. Options: :keywords? true
   keywordizes object keys."
  [s & {:keys [keywords?]}]
  (impl/read s (boolean keywords?)))

(defn write
  "JSON text of x; see the namespace docstring."
  [x]
  (impl/write x))
