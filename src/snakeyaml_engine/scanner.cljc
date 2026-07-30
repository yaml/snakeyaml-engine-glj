;; Derived from go-yaml internal/libyaml/scanner.go.
;; Copyright 2006-2010 Kirill Simonov
;; Copyright 2011-2019 Canonical Ltd
;; Copyright 2025 The go-yaml Project Contributors
;; SPDX-License-Identifier: Apache-2.0 AND MIT
(ns snakeyaml-engine.scanner
  (:require [clojure.string :as str]
            [snakeyaml-engine.reader :as reader]
            [snakeyaml-engine.types :as types]))

;; Scanner layout.
(def reader-slot 0)
(def tokens-slot 1)
(def token-count-slot 2)
(def stream-start-slot 3)
(def stream-end-slot 4)
(def flow-level-slot 5)
(def flow-stack-slot 6)
(def indent-slot 7)
(def indents-slot 8)
(def simple-key-allowed-slot 9)
(def simple-keys-slot 10)
(def parse-comments-slot 11)
(def comments-slot 12)
(def comment-on-line-slot 13)

(def initial-token-capacity 32)

(defn make-scanner
  ([input] (make-scanner input false))
  ([input parse-comments?]
  (object-array
   [(reader/make-reader input)
    (object-array initial-token-capacity)
    0
    false
    false
    0
    []
    -1
    []
    true
    [nil]
    parse-comments?
    []
    false])))

(defn- scanner-error
  ([scanner message]
   (scanner-error scanner nil nil message (reader/mark (aget scanner reader-slot))))
  ([scanner context context-mark message problem-mark]
   (throw
    (ex-info message
             (cond-> {:stage :scanner
                      :mark problem-mark}
               context (assoc :context context
                              :context-mark context-mark))))))

(defn- ensure-token-capacity! [scanner]
  (let [tokens (aget scanner tokens-slot)
        count (aget scanner token-count-slot)]
    (when (= count (clojure.core/count tokens))
      (let [grown (object-array (* 2 count))]
        (loop [i 0]
          (when (< i count)
            (aset grown i (aget tokens i))
            (recur (inc i))))
        (aset scanner tokens-slot grown)))))

(defn- insert-token!
  ([scanner token]
   (insert-token! scanner (aget scanner token-count-slot) token))
  ([scanner index token]
   (ensure-token-capacity! scanner)
   (let [tokens (aget scanner tokens-slot)
         count (aget scanner token-count-slot)]
     (loop [i count]
       (when (> i index)
         (aset tokens i (aget tokens (dec i)))
         (recur (dec i))))
     (aset tokens index token)
     (aset scanner token-count-slot (inc count))
     token)))

(defn token-count [scanner]
  (aget scanner token-count-slot))

(defn token-at [scanner index]
  (when (< index (aget scanner token-count-slot))
    (aget (aget scanner tokens-slot) index)))

(defn token-buffer
  "Return the scanner's internal token buffer without copying it."
  [scanner]
  (aget scanner tokens-slot))

(defn tokens [scanner]
  (let [count (token-count scanner)
        out (transient [])]
    (loop [i 0
           out out]
      (if (= i count)
        (persistent! out)
        (recur (inc i) (conj! out (token-at scanner i)))))))

(defn- cp [scanner]
  (reader/peek-codepoint (aget scanner reader-slot)))

(defn- cp-at [scanner offset]
  (reader/peek-at (aget scanner reader-slot) offset))

(defn- mark [scanner]
  (reader/mark (aget scanner reader-slot)))

(defn- forward! [scanner]
  (reader/forward! (aget scanner reader-slot)))

(defn- forward-line! [scanner]
  (reader/forward-line! (aget scanner reader-slot)))

(defn- line [scanner]
  (reader/line (aget scanner reader-slot)))

(defn- column [scanner]
  (reader/column (aget scanner reader-slot)))

(defn- raw-position [scanner]
  (reader/position (aget scanner reader-slot)))

(defn- blank? [value]
  (or (= value 0x20) (= value 0x09)))

(defn- break-or-zero? [value]
  (or (zero? value) (reader/line-break? value)))

(defn- blank-or-zero? [value]
  (or (blank? value) (break-or-zero? value)))

(defn- space-or-zero? [value]
  (or (= value 0x20) (break-or-zero? value)))

(defn- flow-indicator? [value]
  (or (= value 0x5B) (= value 0x5D)
      (= value 0x7B) (= value 0x7D)
      (= value 0x2C)))

(defn- alpha? [value]
  (or (<= (int \0) value (int \9))
      (<= (int \A) value (int \Z))
      (<= (int \a) value (int \z))
      (= value (int \_))
      (= value (int \-))))

(defn- digit? [value]
  (<= (int \0) value (int \9)))

(defn- hex? [value]
  (or (digit? value)
      (<= (int \A) value (int \F))
      (<= (int \a) value (int \f))))

(defn- hex-value [value]
  (cond
    (digit? value) (- value (int \0))
    (<= (int \A) value (int \F)) (+ 10 (- value (int \A)))
    :else (+ 10 (- value (int \a)))))

(defn- printable? [value]
  (or (= value 0x0A)
      (<= 0x20 value 0x7E)
      (<= 0xA0 value 0xD7FF)
      (<= 0xE000 value 0xFFFD)
      (<= 0x10000 value 0x10FFFF)))

(defn- anchor-char? [value]
  (and (printable? value)
       (not (blank? value))
       (not (reader/line-break? value))
       (not (flow-indicator? value))
       (not (contains? #{(int \/) (int \.) (int \*)
                         (int \&)}
                       value))))

(defn- tag-uri-char? [value verbatim]
  (or (alpha? value)
      (contains? #{(int \;) (int \/) (int \?) (int \:)
                   (int \@) (int \&) (int \=) (int \+)
                   (int \$) (int \.) (int \!) (int \~)
                   (int \*) (int \') (int \() (int \))
                   (int \%)}
                 value)
      (and verbatim (flow-indicator? value))))

(defn- current-simple-key [scanner]
  (let [level (aget scanner flow-level-slot)
        keys (aget scanner simple-keys-slot)]
    (when (< level (count keys))
      (nth keys level))))

(defn- set-simple-key! [scanner key]
  (let [level (aget scanner flow-level-slot)
        keys (aget scanner simple-keys-slot)]
    (aset scanner simple-keys-slot (assoc keys level key))))

(defn- remove-simple-key! [scanner]
  (when-let [key (current-simple-key scanner)]
    (when (:required key)
      (scanner-error scanner
                     "could not find expected ':'"
                     (:mark key)
                     "could not find expected ':'"
                     (mark scanner)))
    (set-simple-key! scanner nil)))

(defn- stale-simple-key! [scanner]
  (when-let [key (current-simple-key scanner)]
    (let [key-mark (:mark key)
          current (mark scanner)]
      (when (or (< (types/mark-line-of key-mark)
                   (types/mark-line-of current))
                (> (- (types/mark-index-of current)
                      (types/mark-index-of key-mark))
                   1024))
        (remove-simple-key! scanner)))))

(defn- save-simple-key! [scanner]
  (when (aget scanner simple-key-allowed-slot)
    (let [required (and (zero? (aget scanner flow-level-slot))
                        (= (aget scanner indent-slot) (column scanner)))]
      (when (current-simple-key scanner)
        (remove-simple-key! scanner))
      (set-simple-key!
       scanner
       {:required required
        :token-index (token-count scanner)
        :mark (mark scanner)}))))

(defn- roll-indent!
  ([scanner column type token-mark]
   (roll-indent! scanner column (token-count scanner) type token-mark))
  ([scanner column token-index type token-mark]
   (when (and (zero? (aget scanner flow-level-slot))
              (< (aget scanner indent-slot) column))
     (aset scanner indents-slot
           (conj (aget scanner indents-slot)
                 (aget scanner indent-slot)))
     (aset scanner indent-slot column)
     (insert-token! scanner token-index
                    (types/token type token-mark token-mark)))))

(defn- unroll-indent! [scanner column]
  (when (zero? (aget scanner flow-level-slot))
    (loop []
      (when (> (aget scanner indent-slot) column)
        (let [at (mark scanner)
              indents (aget scanner indents-slot)]
          (insert-token! scanner (types/token types/block-end-token at at))
          (aset scanner indent-slot (peek indents))
          (aset scanner indents-slot (pop indents))
          (recur))))))

(defn- increase-flow! [scanner type]
  (aset scanner flow-level-slot (inc (aget scanner flow-level-slot)))
  (aset scanner flow-stack-slot (conj (aget scanner flow-stack-slot) type))
  (aset scanner simple-keys-slot (conj (aget scanner simple-keys-slot) nil)))

(defn- decrease-flow! [scanner]
  (when (zero? (aget scanner flow-level-slot))
    (scanner-error scanner "unexpected flow collection end"))
  (remove-simple-key! scanner)
  (aset scanner flow-level-slot (dec (aget scanner flow-level-slot)))
  (aset scanner flow-stack-slot (pop (aget scanner flow-stack-slot)))
  (aset scanner simple-keys-slot (pop (aget scanner simple-keys-slot))))

(defn- flow-sequence? [scanner]
  ;; This intentionally mirrors go-yaml's token-local test rather than using
  ;; the structural flow stack. Once a node has been scanned inside `[ ... ]`,
  ;; an adjacent ':' can introduce its implicit mapping value.
  (when (pos? (token-count scanner))
    (let [type (aget (token-at scanner (dec (token-count scanner)))
                     types/token-type)]
      (or (= type types/flow-entry-token)
          (= type types/flow-sequence-start-token)))))

(defn- fetch-stream-start! [scanner]
  (let [at (mark scanner)]
    (insert-token! scanner (types/token types/stream-start-token at at))
    (aset scanner stream-start-slot true)
    (aset scanner indent-slot -1)
    (aset scanner simple-key-allowed-slot true)))

(defn- fetch-stream-end! [scanner]
  (remove-simple-key! scanner)
  (unroll-indent! scanner -1)
  (let [at (mark scanner)]
    (insert-token! scanner (types/token types/stream-end-token at at)))
  (aset scanner stream-end-slot true)
  (aset scanner simple-key-allowed-slot false))

(defn- append-comment! [scanner type value start end]
  (when (aget scanner parse-comments-slot)
    (let [event (types/event types/comment-event start end)]
      (aset event types/event-value value)
      (aset event types/comment-type type)
      (aset scanner comments-slot
            (conj (aget scanner comments-slot) event)))))

(defn comments [scanner]
  (aget scanner comments-slot))

(defn- token-on-current-line? [scanner at]
  (when (pos? (token-count scanner))
    (let [last (token-at scanner (dec (token-count scanner)))
          type (aget last types/token-type)
          end (aget last types/token-end-mark)]
      (and (not (contains? #{types/stream-start-token
                             types/block-entry-token}
                           type))
           (= (types/mark-line-of end)
              (types/mark-line-of at))))))

(defn- any-token-on-current-line? [scanner at]
  (when (pos? (token-count scanner))
    (let [last (token-at scanner (dec (token-count scanner)))
          end (aget last types/token-end-mark)]
      (= (types/mark-line-of end)
         (types/mark-line-of at)))))

(defn- skip-comment! [scanner]
  (when (= (cp scanner) (int \#))
    (let [start (mark scanner)
          last-token (when (pos? (token-count scanner))
                       (token-at scanner (dec (token-count scanner))))
          follows-block-scalar?
          (and last-token
               (= types/scalar-token
                  (aget last-token types/token-type))
               (contains? #{types/literal-style types/folded-style}
                          (aget last-token types/token-style)))
          type (if (and (not follows-block-scalar?)
                        (token-on-current-line? scanner start))
                 :in-line
                 :block)]
      (forward! scanner)
      (let [value-start (raw-position scanner)]
        (reader/forward-line-run! (aget scanner reader-slot))
        (append-comment!
         scanner type
         (reader/slice (aget scanner reader-slot)
                       value-start (raw-position scanner))
         start (mark scanner))
        (aset scanner comment-on-line-slot true)))))

(defn- scan-to-next-token! [scanner]
  (loop []
    (let [value (cp scanner)]
      (cond
        (= value (int \space))
        (do (forward! scanner) (recur))

        (= value (int \tab))
        (if (or (pos? (aget scanner flow-level-slot))
                (and (any-token-on-current-line? scanner (mark scanner))
                     (or (reader/line-break? (cp-at scanner 1))
                         (= (cp-at scanner 1) (int \#))))
                (and (not (any-token-on-current-line? scanner (mark scanner)))
                     (or (> (column scanner) 1)
                         (and (reader/line-break? (cp-at scanner 1))
                              (let [last (when (pos? (token-count scanner))
                                           (token-at scanner
                                                     (dec (token-count scanner))))]
                                (or (nil? last)
                                    (not (and (= (aget last types/token-type)
                                                 types/scalar-token)
                                              (contains?
                                               #{types/literal-style
                                                 types/folded-style}
                                               (aget last types/token-style))))))))))
          (do (forward! scanner) (recur))
          (scanner-error scanner
                         "found character '\\t' that cannot start any token"))

        (= value (int \#))
        (do (skip-comment! scanner) (recur))

        (reader/line-break? value)
        (do
          (let [start (mark scanner)
                blank? (and (not (aget scanner comment-on-line-slot))
                            (not (token-on-current-line? scanner start)))
                break (forward-line! scanner)]
            (when blank?
              (append-comment! scanner :blank-line break start (mark scanner))))
          (aset scanner comment-on-line-slot false)
          (when (zero? (aget scanner flow-level-slot))
            (aset scanner simple-key-allowed-slot true))
          (recur))

        :else nil))))

(defn- consume-count! [scanner count]
  (dotimes [_ count] (forward! scanner)))

(defn- fetch-document-indicator! [scanner type]
  (unroll-indent! scanner -1)
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)]
    (consume-count! scanner 3)
    (insert-token! scanner (types/token type start (mark scanner)))))

(defn- fetch-flow-start! [scanner type]
  (save-simple-key! scanner)
  (increase-flow! scanner type)
  (aset scanner simple-key-allowed-slot true)
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner (types/token type start (mark scanner)))))

(defn- fetch-flow-end! [scanner type]
  (decrease-flow! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner (types/token type start (mark scanner)))))

(defn- fetch-flow-entry! [scanner]
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot true)
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner
                   (types/token types/flow-entry-token start (mark scanner)))))

(defn- fetch-block-entry! [scanner]
  (when (zero? (aget scanner flow-level-slot))
    (when-not (aget scanner simple-key-allowed-slot)
      (scanner-error scanner
                     "block sequence entries are not allowed in this context"))
    (roll-indent! scanner (column scanner)
                  types/block-sequence-start-token (mark scanner)))
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot true)
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner
                   (types/token types/block-entry-token start (mark scanner)))))

(defn- fetch-key! [scanner]
  (when (zero? (aget scanner flow-level-slot))
    (when-not (aget scanner simple-key-allowed-slot)
      (scanner-error scanner "mapping keys are not allowed in this context"))
    (roll-indent! scanner (column scanner)
                  types/block-mapping-start-token (mark scanner)))
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot
        (zero? (aget scanner flow-level-slot)))
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner (types/token types/key-token start (mark scanner)))))

(defn- adjust-simple-key-indices! [scanner inserted-index]
  (aset scanner simple-keys-slot
        (mapv (fn [key]
                (if (and key (>= (:token-index key) inserted-index))
                  (update key :token-index inc)
                  key))
              (aget scanner simple-keys-slot))))

(defn- fetch-value! [scanner]
  (if-let [key (current-simple-key scanner)]
    (let [index (:token-index key)
          key-mark (:mark key)]
      (when (zero? (aget scanner flow-level-slot))
        (roll-indent! scanner
                      (types/mark-column-of key-mark)
                      index
                      types/block-mapping-start-token
                      key-mark)
        ;; The mapping-start insertion shifts the simple-key insertion point.
        (when (= types/block-mapping-start-token
                 (aget (token-at scanner index) types/token-type))
          (adjust-simple-key-indices! scanner index)))
      (let [key-index (:token-index (current-simple-key scanner))]
        (insert-token! scanner key-index
                       (types/token types/key-token key-mark key-mark))
        (adjust-simple-key-indices! scanner key-index))
      (set-simple-key! scanner nil)
      (aset scanner simple-key-allowed-slot false))
    (do
      (when (zero? (aget scanner flow-level-slot))
        (when-not (aget scanner simple-key-allowed-slot)
          (scanner-error scanner
                         "mapping values are not allowed in this context"))
        (roll-indent! scanner (column scanner)
                      types/block-mapping-start-token (mark scanner)))
      (remove-simple-key! scanner)
      (aset scanner simple-key-allowed-slot
            (zero? (aget scanner flow-level-slot)))))
  (let [start (mark scanner)]
    (forward! scanner)
    (insert-token! scanner
                   (types/token types/value-token start (mark scanner)))))

(defn- chunks->string [chunks]
  (if (empty? chunks)
    ""
    #?(:clj (str/join "" chunks)
       :glj (String/join "" chunks))))

(defn- scan-anchor! [scanner type]
  (save-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)]
    (forward! scanner)
    (let [begin (raw-position scanner)]
      (loop []
        (when (anchor-char? (cp scanner))
          (forward! scanner)
          (recur)))
      (when (= begin (raw-position scanner))
        (scanner-error scanner
                       (if (= type types/alias-token)
                         "did not find expected alphabetic or numeric character"
                         "did not find expected alphabetic or numeric character")))
      (when-not (or (blank-or-zero? (cp scanner))
                    (contains? #{(int \?) (int \:) (int \,)
                                 (int \]) (int \}) (int \%)
                                 (int \@) (int \`)}
                               (cp scanner)))
        (scanner-error scanner
                       "did not find expected alphabetic or numeric character"))
      (insert-token!
       scanner
       (types/token type start (mark scanner)
                    (reader/slice (aget scanner reader-slot)
                                  begin (raw-position scanner))
                    types/any-style)))))

(defn- scan-hex-escape! [scanner length]
  (loop [i 0 value 0]
    (if (= i length)
      value
      (let [c (cp scanner)]
        (when-not (hex? c)
          (scanner-error scanner
                         "did not find expected hexadecimal number"))
        (forward! scanner)
        (recur (inc i) (+ (* value 16) (hex-value c)))))))

(def escape-values
  {(int \0) 0x00
   (int \a) 0x07
   (int \b) 0x08
   0x09 0x09
   (int \t) 0x09
   (int \n) 0x0A
   (int \v) 0x0B
   (int \f) 0x0C
   (int \r) 0x0D
   (int \e) 0x1B
   (int \space) 0x20
   (int \") 0x22
   (int \/) 0x2F
   (int \\) 0x5C
   (int \N) 0x85
   (int \_) 0xA0
   (int \L) 0x2028
   (int \P) 0x2029})

(declare document-indicator?)

(defn- scan-flow-scalar! [scanner single?]
  (save-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)
        quote (cp scanner)
        r (aget scanner reader-slot)]
    (forward! scanner)
    (loop [chunks []]
      (when (document-indicator? scanner)
        (scanner-error scanner
                       "found unexpected document indicator"))
      (when (zero? (cp scanner))
        (scanner-error scanner
                       "found unexpected end of stream while scanning a quoted scalar"))
      (let [content
            (loop [chunks chunks]
              (let [value (cp scanner)]
                (cond
                  (blank? value)
                  {:chunks chunks :escaped-break false}

                  (reader/line-break? value)
                  {:chunks chunks :escaped-break false}

                  (and single? (= value quote)
                       (= (cp-at scanner 1) quote))
                  (do
                    (consume-count! scanner 2)
                    (recur (conj chunks "'")))

                  (= value quote)
                  {:chunks chunks :done true}

                  (and (not single?) (= value (int \\))
                       (reader/line-break? (cp-at scanner 1)))
                  (do
                    (forward! scanner)
                    (forward-line! scanner)
                    {:chunks chunks :escaped-break true})

                  (and (not single?) (= value (int \\)))
                  (do
                    (forward! scanner)
                    (let [escaped (cp scanner)]
                      (cond
                        (contains? escape-values escaped)
                        (do
                          (forward! scanner)
                          (recur
                           (conj chunks
                                 (reader/codepoint-string
                                  (get escape-values escaped)))))

                        (or (= escaped (int \x))
                            (= escaped (int \u))
                            (= escaped (int \U)))
                        (let [length (case escaped
                                       120 2
                                       117 4
                                       85 8)]
                          (forward! scanner)
                          (let [codepoint
                                (scan-hex-escape! scanner length)]
                            (when (or (> codepoint 0x10FFFF)
                                      (<= 0xD800 codepoint 0xDFFF))
                              (scanner-error
                               scanner
                               "found invalid Unicode character escape code"))
                            (recur
                             (conj chunks
                                   (reader/codepoint-string codepoint)))))

                        :else
                        (scanner-error scanner
                                       "found unknown escape character"))))

                  :else
                  (let [begin (raw-position scanner)]
                    (reader/forward-flow-run! r quote single?)
                    (recur
                     (conj chunks
                           (reader/slice r begin
                                         (raw-position scanner))))))))]
        (if (:done content)
          (do
            (forward! scanner)
            (insert-token!
             scanner
             (types/token types/scalar-token start (mark scanner)
                          (chunks->string (:chunks content))
                          (if single?
                            types/single-quoted-style
                            types/double-quoted-style))))
          (let [space-state
                (loop [leading? (:escaped-break content)
                       leading-break nil
                       trailing-breaks []
                       whitespaces []]
                  (let [value (cp scanner)]
                    (cond
                      (blank? value)
                      (let [begin (raw-position scanner)]
                        (forward! scanner)
                        (recur leading?
                               leading-break
                               trailing-breaks
                               (if leading?
                                 whitespaces
                                 (conj whitespaces
                                       (reader/slice
                                        r begin
                                        (raw-position scanner))))))

                      (reader/line-break? value)
                      (let [line-break (forward-line! scanner)]
                        (if leading?
                          (recur true leading-break
                                 (conj trailing-breaks line-break)
                                 whitespaces)
                          (recur true line-break [] [])))

                      :else
                      {:leading leading?
                       :leading-break leading-break
                       :trailing-breaks trailing-breaks
                       :whitespaces whitespaces})))
                chunks
                (if (:leading space-state)
                  (let [leading-break (:leading-break space-state)
                        trailing-breaks (:trailing-breaks space-state)]
                    (if (= leading-break "\n")
                      (if (empty? trailing-breaks)
                        (conj (:chunks content) " ")
                        (into (:chunks content) trailing-breaks))
                      (into
                       (cond-> (:chunks content)
                         leading-break (conj leading-break))
                       trailing-breaks)))
                  (into (:chunks content)
                        (:whitespaces space-state)))]
            (recur chunks)))))))

(defn- document-indicator? [scanner]
  (and (= 1 (column scanner))
       (or (and (= (cp scanner) (int \-))
                (= (cp-at scanner 1) (int \-))
                (= (cp-at scanner 2) (int \-)))
           (and (= (cp scanner) (int \.))
                (= (cp-at scanner 1) (int \.))
                (= (cp-at scanner 2) (int \.))))
       (blank-or-zero? (cp-at scanner 3))))

(defn- flow-scalar-end? [scanner]
  (let [value (cp scanner)]
    (or (= value (int \,))
        (= value (int \[))
        (= value (int \]))
        (= value (int \{))
        (= value (int \}))
        (and (= value (int \?))
             (blank-or-zero? (cp-at scanner 1)))
        (and (= value (int \:))
             (or (= (cp-at scanner 1) (int \space))
                 (= (cp-at scanner 1) (int \,))
                 (= (cp-at scanner 1) (int \]))
                 (= (cp-at scanner 1) (int \})))))))

(defn- scan-plain-scalar! [scanner]
  (save-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)
        r (aget scanner reader-slot)
        indent (inc (aget scanner indent-slot))]
    (loop [chunks []
           leading-break nil
           trailing-breaks []
           whitespaces nil
           leading-blanks false
           end-mark start]
      (if (or (document-indicator? scanner)
              (= (cp scanner) (int \#)))
        (do
          (insert-token!
           scanner
           (types/token types/scalar-token start end-mark
                        (chunks->string chunks) types/plain-style))
          (when leading-blanks
            (aset scanner simple-key-allowed-slot true)))
        (let [segment-start (raw-position scanner)]
          (reader/forward-plain-run!
           r (pos? (aget scanner flow-level-slot)))
          (let [segment-end (raw-position scanner)
                has-segment (< segment-start segment-end)
                chunks
                (if has-segment
                  (let [chunks
                        (cond
                          leading-blanks
                          (if (= leading-break "\n")
                            (conj chunks
                                  (if (empty? trailing-breaks)
                                    " "
                                    (chunks->string trailing-breaks)))
                            (into (conj chunks leading-break)
                                  trailing-breaks))

                          whitespaces
                          (conj chunks whitespaces)

                          :else chunks)]
                    (conj chunks (reader/slice r segment-start segment-end)))
                  chunks)
                end-mark (if has-segment (mark scanner) end-mark)
                value (cp scanner)]
            (if-not (or (blank? value) (reader/line-break? value))
              (do
                (insert-token!
                 scanner
                 (types/token types/scalar-token start end-mark
                              (chunks->string chunks) types/plain-style))
                (when leading-blanks
                  (aset scanner simple-key-allowed-slot true)))
              (let [space-start (raw-position scanner)
                    state
                    (loop [leading? false
                           first-break nil
                           trailing []
                           saw-break? false]
                      (let [value (cp scanner)]
                        (cond
                          (blank? value)
                          (do
                            (when (and saw-break?
                                       (= value (int \tab))
                                       (or (not (reader/line-break?
                                                 (cp-at scanner 1)))
                                           (> (column scanner) indent)))
                              (scanner-error scanner
                                             "found a tab character that violates indentation"))
                            (forward! scanner)
                            (recur leading? first-break trailing saw-break?))

                          (reader/line-break? value)
                          (let [line-break (forward-line! scanner)]
                            (if saw-break?
                              (recur true first-break
                                     (conj trailing line-break) true)
                              (recur true line-break [] true)))

                          :else
                          {:leading leading?
                           :first first-break
                           :trailing trailing
                           :saw-break saw-break?})))
                    saw-break? (:saw-break state)
                    whitespace (when-not saw-break?
                                 (reader/slice r space-start
                                               (raw-position scanner)))]
                (if (and (zero? (aget scanner flow-level-slot))
                         saw-break?
                         (< (column scanner) indent))
                  (do
                    (insert-token!
                     scanner
                     (types/token types/scalar-token start end-mark
                                  (chunks->string chunks) types/plain-style))
                    (aset scanner simple-key-allowed-slot true))
                  (recur chunks
                         (:first state)
                         (:trailing state)
                         whitespace
                         saw-break?
                         end-mark))))))))))

(defn- percent-byte! [scanner]
  (when-not (= (cp scanner) (int \%))
    (scanner-error scanner "expected URI escape sequence"))
  (forward! scanner)
  (let [a (cp scanner)
        b (cp-at scanner 1)]
    (when-not (and (hex? a) (hex? b))
      (scanner-error scanner
                     "did not find URI escaped octet"))
    (consume-count! scanner 2)
    (+ (* 16 (hex-value a)) (hex-value b))))

(defn- scan-percent-codepoint! [scanner]
  (let [first (percent-byte! scanner)
        width (cond
                (< first 0x80) 1
                (= (bit-and first 0xE0) 0xC0) 2
                (= (bit-and first 0xF0) 0xE0) 3
                (= (bit-and first 0xF8) 0xF0) 4
                :else
                (scanner-error scanner "found an incorrect leading UTF-8 octet"))
        value (case width
                1 (bit-and first 0x7F)
                2 (bit-and first 0x1F)
                3 (bit-and first 0x0F)
                4 (bit-and first 0x07))]
    (loop [i 1 value value]
      (if (= i width)
        (do
          (when (or (> value 0x10FFFF)
                    (<= 0xD800 value 0xDFFF))
            (scanner-error scanner "found an invalid UTF-8 character"))
          value)
        (let [octet (percent-byte! scanner)]
          (when-not (= (bit-and octet 0xC0) 0x80)
            (scanner-error scanner
                           "found an incorrect trailing UTF-8 octet"))
          (recur (inc i)
                 (+ (bit-shift-left value 6)
                    (bit-and octet 0x3F))))))))

(defn- scan-tag-uri! [scanner verbatim head]
  (loop [chunks (if (and head (> (count head) 1))
                  [(subs head 1)]
                  [])
         found (if (seq head) 1 0)]
    (let [value (cp scanner)]
      (if (tag-uri-char? value verbatim)
        (if (= value (int \%))
          (recur (conj chunks
                       (reader/codepoint-string
                        (scan-percent-codepoint! scanner)))
                 1)
          (let [start (raw-position scanner)]
            (forward! scanner)
            (recur (conj chunks
                         (reader/slice (aget scanner reader-slot)
                                       start (raw-position scanner)))
                   1)))
        (do
          (when (zero? found)
            (scanner-error scanner "did not find expected tag URI"))
          (when (and (not verbatim)
                     (not (blank-or-zero? value))
                     (<= 0x20 value 0x7E))
            (scanner-error
             scanner
             (str "found character '"
                  (reader/codepoint-string value)
                  "' that is not allowed in a YAML tag")))
          (chunks->string chunks))))))

(defn- scan-tag-handle! [scanner directive?]
  (when-not (= (cp scanner) (int \!))
    (scanner-error scanner "did not find expected '!'"))
  (let [r (aget scanner reader-slot)
        start (raw-position scanner)]
    (forward! scanner)
    (loop []
      (when (alpha? (cp scanner))
        (forward! scanner)
        (recur)))
    (when (= (cp scanner) (int \!))
      (forward! scanner))
    (let [handle (reader/slice r start (raw-position scanner))]
      (when (and directive?
                 (not= handle "!")
                 (not (str/ends-with? handle "!")))
        (scanner-error scanner "did not find expected '!'"))
      handle)))

(defn- scan-tag! [scanner]
  (save-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)
        [handle suffix]
        (if (= (cp-at scanner 1) (int \<))
          (do
            (consume-count! scanner 2)
            (let [suffix (scan-tag-uri! scanner true nil)]
              (when-not (= (cp scanner) (int \>))
                (scanner-error scanner "did not find the expected '>'"))
              (forward! scanner)
              ["" suffix]))
          (let [candidate (scan-tag-handle! scanner false)]
            (if (and (> (count candidate) 1)
                     (str/ends-with? candidate "!"))
              [candidate (scan-tag-uri! scanner false nil)]
              (let [suffix (scan-tag-uri! scanner false candidate)]
                (if (empty? suffix)
                  ["" "!"]
                  ["!" suffix])))))]
    (when-not (blank-or-zero? (cp scanner))
      (scanner-error scanner
                     "did not find expected whitespace or line break"))
    (let [token (types/token types/tag-token start (mark scanner)
                             handle types/any-style)]
      (aset token types/token-suffix suffix)
      (insert-token! scanner token))))

(defn- skip-blanks! [scanner]
  (loop []
    (when (blank? (cp scanner))
      (forward! scanner)
      (recur))))

(defn- skip-spaces! [scanner]
  (loop []
    (when (= (cp scanner) (int \space))
      (forward! scanner)
      (recur))))

(defn- scan-word! [scanner predicate]
  (let [r (aget scanner reader-slot)
        start (raw-position scanner)]
    (loop []
      (when (predicate (cp scanner))
        (forward! scanner)
        (recur)))
    (reader/slice r start (raw-position scanner))))

(defn- scan-version-number! [scanner]
  (let [value (scan-word! scanner digit?)]
    (when (empty? value)
      (scanner-error scanner "did not find expected version number"))
    (when (> (count value) 2)
      (scanner-error scanner "found extremely long version number"))
    #?(:clj (Integer/parseInt value)
       :glj (let [[n _] (strconv.Atoi value)] n))))

(defn- finish-directive-line! [scanner]
  (let [before (raw-position scanner)]
    (skip-spaces! scanner)
    (when (= (cp scanner) (int \#))
      (when (= before (raw-position scanner))
        (scanner-error scanner
                       "expected a digit or space before comment"))
      ;; SnakeYAML consumes comments attached to directives without emitting
      ;; CommentEvent objects.
      (let [parse-comments? (aget scanner parse-comments-slot)]
        (aset scanner parse-comments-slot false)
        (skip-comment! scanner)
        (aset scanner parse-comments-slot parse-comments?))))
  (when-not (break-or-zero? (cp scanner))
    (scanner-error scanner
                   "did not find expected comment or line break"))
  (when (reader/line-break? (cp scanner))
    (forward-line! scanner)))

(defn- scan-directive! [scanner]
  (unroll-indent! scanner -1)
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot false)
  (let [start (mark scanner)]
    (forward! scanner)
    (let [name (scan-word! scanner alpha?)]
      (when (empty? name)
        (scanner-error scanner "could not find expected directive name"))
      (when-not (blank-or-zero? (cp scanner))
        (scanner-error scanner
                       "found unexpected non-alphabetical character"))
      (case name
        "YAML"
        (do
          (skip-spaces! scanner)
          (let [major (scan-version-number! scanner)]
            (when-not (= (cp scanner) (int \.))
              (scanner-error scanner "did not find expected digit or '.' character"))
            (forward! scanner)
            (let [minor (scan-version-number! scanner)
                  token (types/token types/version-directive-token
                                     start (mark scanner))]
              (aset token types/token-major major)
              (aset token types/token-minor minor)
              (finish-directive-line! scanner)
              (insert-token! scanner token))))

        "TAG"
        (do
          (skip-blanks! scanner)
          (let [handle (scan-tag-handle! scanner true)]
            (when-not (blank? (cp scanner))
              (scanner-error scanner "did not find expected whitespace"))
            (skip-blanks! scanner)
            (let [prefix (scan-tag-uri! scanner true nil)
                  token (types/token types/tag-directive-token
                                     start (mark scanner)
                                     handle types/any-style)]
              (aset token types/token-prefix prefix)
              (finish-directive-line! scanner)
              (insert-token! scanner token))))

        ;; Reserved directives are ignored by SnakeYAML after validating the
        ;; directive name and its separating whitespace.
        (do
          (loop []
            (when-not (break-or-zero? (cp scanner))
              (forward! scanner)
              (recur)))
          (when (reader/line-break? (cp scanner))
            (forward-line! scanner)))))))

(defn- scan-block-scalar-breaks! [scanner specified-indent]
  (loop [breaks []
         max-indent 0]
    (loop []
      (when (and (or (zero? specified-indent)
                     (< (column scanner) specified-indent))
                 (= (cp scanner) (int \space)))
        (forward! scanner)
        (recur)))
    (let [max-indent (max max-indent (column scanner))]
      (if (reader/line-break? (cp scanner))
        (recur (conj breaks (forward-line! scanner)) max-indent)
        {:breaks breaks
         :max-indent max-indent}))))

(defn- scan-block-scalar! [scanner literal?]
  (remove-simple-key! scanner)
  (aset scanner simple-key-allowed-slot true)
  (let [start (mark scanner)]
    (forward! scanner)
    (let [[chomping increment]
          (loop [chomping 0 increment 0 seen 0]
            (if (= seen 2)
              [chomping increment]
              (let [value (cp scanner)]
                (cond
                  (and (zero? chomping)
                       (or (= value (int \+)) (= value (int \-))))
                  (do
                    (forward! scanner)
                    (recur (if (= value (int \+)) 1 -1)
                           increment (inc seen)))

                  (and (zero? increment) (digit? value))
                  (do
                    (when (= value (int \0))
                      (scanner-error scanner
                                     "found an indentation indicator equal to 0"))
                    (forward! scanner)
                    (recur chomping (- value (int \0)) (inc seen)))

                  :else [chomping increment]))))
          header-end (raw-position scanner)
          _ (skip-blanks! scanner)]
      (when (= (cp scanner) (int \#))
        (when (= header-end (raw-position scanner))
          (scanner-error scanner
                         "expected chomping or indentation indicators"))
        (skip-comment! scanner))
      (when-not (break-or-zero? (cp scanner))
        (scanner-error scanner
                       "did not find expected comment or line break"))
      (when (reader/line-break? (cp scanner))
        (forward-line! scanner))
      (let [specified-indent
            (if (pos? increment)
              (if (neg? (aget scanner indent-slot))
                (inc increment)
                (+ (aget scanner indent-slot) increment))
              0)
            initial (scan-block-scalar-breaks! scanner specified-indent)
            _ (when (and (zero? specified-indent)
                         (not (zero? (cp scanner)))
                         (> (:max-indent initial) (column scanner)))
                (scanner-error
                 scanner
                 "leading empty lines contain more spaces than the first non-empty line"))
            indent (if (pos? specified-indent)
                     specified-indent
                     (max (if (neg? (aget scanner indent-slot)) 2 1)
                          (inc (aget scanner indent-slot))
                          (:max-indent initial)))]
        (loop [chunks []
               leading-break nil
               trailing-breaks (:breaks initial)
               leading-blank false]
          (if (or (not= (column scanner) indent)
                  (zero? (cp scanner)))
            (do
              (when (and (= (cp scanner) (int \tab))
                         (= (column scanner) 1))
                (scanner-error
                 scanner
                 "found a tab character that cannot start any token"))
              (let [chunks (if (not= chomping -1)
                           (cond-> chunks
                             leading-break (conj leading-break))
                           chunks)
                  chunks (if (= chomping 1)
                           (into chunks trailing-breaks)
                           chunks)
                  value (chunks->string chunks)
                  value (if (and (zero? chomping)
                                 (not (empty? value))
                                 (or (and (zero? (cp scanner))
                                          (or (str/ends-with?
                                               (reader/input
                                                (aget scanner reader-slot))
                                               "\n")
                                              (str/ends-with?
                                               (reader/input
                                                (aget scanner reader-slot))
                                               "\r")))
                                     (str/ends-with? value " ")
                                     (str/ends-with? value "\t"))
                                 (not (str/ends-with? value "\n")))
                          (str value "\n")
                          value)]
              (insert-token!
               scanner
               (types/token types/scalar-token start (mark scanner)
                            value
                            (if literal?
                              types/literal-style
                              types/folded-style)))))
            (let [trailing-blank (blank? (cp scanner))
                  chunks
                  (if (and (not literal?)
                           (not leading-blank)
                           (not trailing-blank)
                           (= leading-break "\n"))
                    (if (empty? trailing-breaks)
                      (conj chunks " ")
                      chunks)
                    (cond-> chunks
                      leading-break (conj leading-break)))
                  chunks (into chunks trailing-breaks)
                  line-start (raw-position scanner)]
              (reader/forward-line-run!
               (aget scanner reader-slot))
              (let [chunks (conj chunks
                                 (reader/slice
                                  (aget scanner reader-slot)
                                  line-start (raw-position scanner)))
                    leading-break (when (reader/line-break? (cp scanner))
                                    (forward-line! scanner))
                    following (scan-block-scalar-breaks! scanner indent)]
                (recur chunks leading-break (:breaks following)
                       trailing-blank)))))))))

(defn- plain-start? [scanner]
  (let [value (cp scanner)
        next (cp-at scanner 1)]
    (or
     (not (or (blank-or-zero? value)
              (contains? #{(int \-) (int \?) (int \:) (int \,)
                           (int \[) (int \]) (int \{) (int \})
                           (int \#) (int \&) (int \*) (int \!)
                           (int \|) (int \>) (int \') (int \")
                           (int \%) (int \@) (int \`)}
                         value)))
     (and (= value (int \-))
          (zero? (aget scanner flow-level-slot))
          (not (blank? next)))
     (and (= value (int \?))
          (not (blank-or-zero? next)))
     (and (= value (int \:))
          (zero? (aget scanner flow-level-slot))
          (not (blank-or-zero? next))))))

(defn- fetch-next-token! [scanner]
  (if-not (aget scanner stream-start-slot)
    (fetch-stream-start! scanner)
    (do
      (scan-to-next-token! scanner)
      (stale-simple-key! scanner)
      (unroll-indent! scanner (column scanner))
      (let [value (cp scanner)]
        (cond
          (zero? value)
          (fetch-stream-end! scanner)

          (and (= 1 (column scanner)) (= value (int \%)))
          (scan-directive! scanner)

          (and (= 1 (column scanner))
               (= value (int \-))
               (= (cp-at scanner 1) (int \-))
               (= (cp-at scanner 2) (int \-))
               (blank-or-zero? (cp-at scanner 3)))
          (fetch-document-indicator! scanner types/document-start-token)

          (and (= 1 (column scanner))
               (= value (int \.))
               (= (cp-at scanner 1) (int \.))
               (= (cp-at scanner 2) (int \.))
               (blank-or-zero? (cp-at scanner 3)))
          (fetch-document-indicator! scanner types/document-end-token)

          (= value (int \[))
          (fetch-flow-start! scanner types/flow-sequence-start-token)

          (= value (int \{))
          (fetch-flow-start! scanner types/flow-mapping-start-token)

          (= value (int \]))
          (fetch-flow-end! scanner types/flow-sequence-end-token)

          (= value (int \}))
          (fetch-flow-end! scanner types/flow-mapping-end-token)

          (= value (int \,))
          (fetch-flow-entry! scanner)

          (and (= value (int \-))
               (blank-or-zero? (cp-at scanner 1)))
          (fetch-block-entry! scanner)

          (and (= value (int \?))
               (blank-or-zero? (cp-at scanner 1)))
          (fetch-key! scanner)

          (and (= value (int \:))
               (or (and (pos? (aget scanner flow-level-slot))
                        (not (flow-sequence? scanner)))
                   (blank-or-zero? (cp-at scanner 1))))
          (fetch-value! scanner)

          (= value (int \*))
          (scan-anchor! scanner types/alias-token)

          (= value (int \&))
          (scan-anchor! scanner types/anchor-token)

          (= value (int \!))
          (scan-tag! scanner)

          (and (= value (int \|))
               (zero? (aget scanner flow-level-slot)))
          (scan-block-scalar! scanner true)

          (and (= value (int \>))
               (zero? (aget scanner flow-level-slot)))
          (scan-block-scalar! scanner false)

          (= value (int \'))
          (scan-flow-scalar! scanner true)

          (= value (int \"))
          (scan-flow-scalar! scanner false)

          (plain-start? scanner)
          (scan-plain-scalar! scanner)

          :else
          (scanner-error scanner
                         "found character that cannot start any token"))))))

(defn scan
  "Scan a YAML string into the internal go-yaml token representation."
  ([input] (scan input false))
  ([input parse-comments?]
  (let [scanner (make-scanner input parse-comments?)]
    (loop []
      (when-not (aget scanner stream-end-slot)
        (fetch-next-token! scanner)
        (recur)))
    scanner)))
