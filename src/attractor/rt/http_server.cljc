(ns attractor.rt.http-server
  "HTTP server front with an explicit lifecycle. No portable implementation
   exists, so only the dialects with a host implementation are supported.

   (start! handler {:keys [host port]}) binds host:port (host \"\" listens on
   every interface; port 0 picks a free port), starts serving, and returns a
   handle {:port long :stop! (fn []) ...}. :port is the bound port. A
   non-integer port or a bind failure throws from start!. The server is owned by a scope of its own,
   opened under the caller's current scope: (stop!) closes it, and closing an
   enclosing scope stops the server too. (stop!) returns once the listener is
   closed and is idempotent. (wait handle) blocks until the server stops,
   returning nil after a stop and throwing the error a server that failed on
   its own reported.

   The handler takes the request map let-go's native server builds today, an
   http/Request record with :request-method (a lower-case keyword: :get,
   :post, ...), :scheme, :uri (path plus query), :path, :query-string (\"\"
   when absent), :body (a string, \"\" when empty), :remote-addr,
   :server-addr, :server-port, :content-type and :headers (lower-case string
   names; nil when the request had none). It returns {:status :headers
   :body}; :status defaults to 200. A string body is sent whole; a lazy-seq or
   channel body is streamed, each element written and flushed as it is
   realised, so a handler can pace a response (SSE). A vector body is
   concatenated and sent whole."
  (:require #?(:lg [attractor.rt.impl.lg.http-server :as impl])))

(def implementation impl/id)

(defn start!
  "Binds and starts a server; see the namespace docstring."
  [handler opts]
  (impl/start! handler opts))

(defn wait
  "Blocks until the server behind handle stops; see the namespace docstring."
  [handle]
  (impl/wait handle))
