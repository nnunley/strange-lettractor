(ns attractor.rt.http
  "HTTP client front. No portable implementation exists, so only the
   dialects with a host implementation are supported.

   (request opts) performs one request and returns the response, read with
   :status, :headers (lower-cased names) and :body. opts: :method :url
   :headers :body, :timeout {:connect :request :stream_read} in seconds, and
   :as :stream for a body that is a closeable reader (read it with
   attractor.rt.io/line-seq, close it with attractor.rt.io/close). The
   request runs under the current scope: closing the scope aborts it, and a
   stream body's reads fail. A timeout or an abort throws ex-info with the
   native message and :category one of :http-connect-timeout
   :http-request-timeout :http-stream-read-timeout :http-cancelled; other
   failures are thrown unchanged.

   A stream body's read failures come from the reader, not from request;
   (typed-error e) gives such an error the same :category."
  (:require #?(:lg [attractor.rt.impl.lg.http :as impl])))

(def implementation impl/id)

(defn request
  "Performs one HTTP request; see the namespace docstring."
  [opts]
  (impl/request opts))

;; Whether request aborts on scope cancellation, read by callers that need it.
(alter-meta! #'request assoc :scope-cancellation impl/scope-cancellation)

(defn typed-error
  "e with the :category its message names (see the namespace docstring), or
   e unchanged."
  [e]
  (impl/typed-error e))
