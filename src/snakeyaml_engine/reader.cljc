;; Derived from go-yaml internal/libyaml/reader.go and scanner.go's character
;; advancement helpers.
;; Copyright 2006-2010 Kirill Simonov
;; Copyright 2011-2019 Canonical Ltd
;; Copyright 2025 The go-yaml Project Contributors
;; SPDX-License-Identifier: Apache-2.0 AND MIT
(ns snakeyaml-engine.reader
  (:require [snakeyaml-engine.types :as types]))

;; Reader layout. JVM Clojure scans UTF-16 code units directly. Glojure scans
;; the native string's UTF-8 bytes through its constant-time CharAt primitive,
;; avoiding the JVM-compatible String.charAt bridge that materializes all
;; UTF-16 units for every call. Marks remain code-point based, matching
;; go-yaml.
(def input-slot 0)
(def buffer-slot 1)
(def position-slot 2)
(def end-slot 3)
(def index-slot 4)
(def line-slot 5)
(def column-slot 6)
(def byte-offset-slot 7)
(def cache-position-slot 8)
(def cache-codepoint-slot 9)
(def cache-width-slot 10)
(def slice-offset-slot 11)

(defn- reader-error [message offset]
  (throw (ex-info message {:stage :reader :index offset})))

(defn- allowed-codepoint? [value]
  (or (= value 0x09)
      (= value 0x0A)
      (= value 0x0D)
      (<= 0x20 value 0x7E)
      (<= 0x7F value 0x9F)
      (<= 0xA0 value 0xD7FF)
      (<= 0xE000 value 0xFFFD)
      (<= 0x10000 value 0x10FFFF)))

(defn- pack [codepoint width]
  (+ (* codepoint 8) width))

(defn- packed-codepoint [packed]
  (quot packed 8))

(defn- packed-width [packed]
  (rem packed 8))

(defn- string-char-at [input position]
  (.charAt ^String input position))

(defn- decode-string [input position end offset]
  (let [first (int (string-char-at input position))]
    (cond
      (<= 0xD800 first 0xDBFF)
      (if (>= (inc position) end)
        (reader-error "incomplete UTF-16 surrogate pair" offset)
        (let [second (int (string-char-at input (inc position)))]
          (if (<= 0xDC00 second 0xDFFF)
            (pack (+ 0x10000
                     (bit-shift-left (bit-and first 0x3FF) 10)
                     (bit-and second 0x3FF))
                  2)
            (reader-error
             (str "expected low surrogate area (value: " second ")")
             offset))))

      (<= 0xDC00 first 0xDFFF)
      (reader-error
       (str "unexpected low surrogate area (value: " first ")")
       offset)

      :else
      (pack first 1))))

(defn- byte-at [input position]
  #?(:clj 0
     :glj
     (bit-and
      0xFF
      (int
       (github.com:glojurelang:glojure:pkg:lang.CharAt
        input position)))))

(defn- continuation-byte [input position end offset]
  (when (>= position end)
    (reader-error "incomplete UTF-8 octet sequence" offset))
  (let [value (byte-at input position)]
    (when-not (= (bit-and value 0xC0) 0x80)
      (reader-error
       (str "invalid trailing UTF-8 octet (value: " value ")")
       offset))
    (bit-and value 0x3F)))

(defn- decode-bytes [input position end offset]
  (let [first (byte-at input position)]
    (cond
      (< first 0x80)
      (pack first 1)

      (<= 0xC2 first 0xDF)
      (let [b1 (continuation-byte input (inc position) end (inc offset))]
        (pack (+ (bit-shift-left (bit-and first 0x1F) 6) b1) 2))

      (<= 0xE0 first 0xEF)
      (let [b1-raw (when (< (inc position) end)
                     (byte-at input (inc position)))
            b1 (continuation-byte input (inc position) end (inc offset))
            b2 (continuation-byte input (+ position 2) end (+ offset 2))]
        (when (or (and (= first 0xE0) (< b1-raw 0xA0))
                  (and (= first 0xED) (>= b1-raw 0xA0)))
          (reader-error "invalid UTF-8 code point" offset))
        (pack (+ (bit-shift-left (bit-and first 0x0F) 12)
                 (bit-shift-left b1 6)
                 b2)
              3))

      (<= 0xF0 first 0xF4)
      (let [b1-raw (when (< (inc position) end)
                     (byte-at input (inc position)))
            b1 (continuation-byte input (inc position) end (inc offset))
            b2 (continuation-byte input (+ position 2) end (+ offset 2))
            b3 (continuation-byte input (+ position 3) end (+ offset 3))]
        (when (or (and (= first 0xF0) (< b1-raw 0x90))
                  (and (= first 0xF4) (> b1-raw 0x8F)))
          (reader-error "invalid UTF-8 code point" offset))
        (pack (+ (bit-shift-left (bit-and first 0x07) 18)
                 (bit-shift-left b1 12)
                 (bit-shift-left b2 6)
                 b3)
              4))

      :else
      (reader-error
       (str "invalid leading UTF-8 octet (value: " first ")")
       offset))))

(defn- decode-at [reader position offset]
  (let [end (aget reader end-slot)]
    (if (>= position end)
      (pack 0 0)
      #?(:clj
         (decode-string (aget reader input-slot) position end offset)
         :glj
         (decode-bytes (aget reader buffer-slot) position end offset)))))

(defn- current-packed [reader]
  (let [position (aget reader position-slot)]
    (if (= position (aget reader cache-position-slot))
      (pack (aget reader cache-codepoint-slot)
            (aget reader cache-width-slot))
      (let [packed (decode-at reader position (aget reader byte-offset-slot))
            codepoint (packed-codepoint packed)
            width (packed-width packed)]
        (aset reader cache-position-slot position)
        (aset reader cache-codepoint-slot codepoint)
        (aset reader cache-width-slot width)
        packed))))

(defn make-reader
  "Create a reader over a YAML string. nil is treated as an empty string."
  [input]
  (let [input (or input "")]
    (when-not (string? input)
      (throw (ex-info "YAML input must be a string"
                      {:stage :reader :value input})))
    (let [buffer #?(:clj nil :glj input)
          end #?(:clj (.length ^String input) :glj (count buffer))
          reader (object-array
                  [input buffer 0 end 0 1 1 0 -1 0 0 0])]
      ;; A decoded UTF-8 BOM is not part of the YAML character stream.
      (when (= 0xFEFF (packed-codepoint (current-packed reader)))
        (let [width (packed-width (current-packed reader))]
          (aset reader position-slot width)
          (aset reader byte-offset-slot 3)
          #?(:glj (aset reader slice-offset-slot 1))
          (aset reader cache-position-slot -1)))
      reader)))

(defn position [reader]
  #?(:clj (aget reader position-slot)
     :glj (+ (aget reader index-slot)
             (aget reader slice-offset-slot))))

(defn input [reader]
  (aget reader input-slot))

(defn line [reader]
  (aget reader line-slot))

(defn column [reader]
  (aget reader column-slot))

(defn byte-offset [reader]
  (aget reader byte-offset-slot))

(defn mark [reader]
  (types/mark (aget reader index-slot)
              (aget reader line-slot)
              (aget reader column-slot)))

(defn peek-codepoint
  "Return the current code point, or zero at end of input."
  [reader]
  (let [packed (current-packed reader)
        value (packed-codepoint packed)]
    (when (and (pos? (packed-width packed))
               (not (allowed-codepoint? value)))
      (reader-error
       (str "control characters are not allowed (value: " value ")")
       (aget reader byte-offset-slot)))
    value))

(defn peek-at
  "Return the code point `offset` characters ahead, or zero past EOF."
  [reader offset]
  (loop [position (aget reader position-slot)
         byte-offset (aget reader byte-offset-slot)
         left offset]
    (let [packed (decode-at reader position byte-offset)
          value (packed-codepoint packed)
          width (packed-width packed)]
      (if (or (zero? left) (zero? width))
        (do
          (when (and (pos? width) (not (allowed-codepoint? value)))
            (reader-error
             (str "control characters are not allowed (value: " value ")")
             byte-offset))
          value)
        (recur (+ position width)
               (+ byte-offset
                  (cond
                    (<= value 0x7F) 1
                    (<= value 0x7FF) 2
                    (<= value 0xFFFF) 3
                    :else 4))
               (dec left))))))

(defn eof? [reader]
  (zero? (peek-codepoint reader)))

(defn- utf8-codepoint-width [value]
  (cond
    (<= value 0x7F) 1
    (<= value 0x7FF) 2
    (<= value 0xFFFF) 3
    :else 4))

(declare line-break?)

(defn- commit-run! [reader position byte-offset index column]
  (aset reader position-slot position)
  (aset reader byte-offset-slot byte-offset)
  (aset reader index-slot index)
  (aset reader column-slot column)
  (aset reader cache-position-slot -1))

(defn- blank-break-or-zero? [value]
  (or (zero? value)
      (= value 0x20)
      (= value 0x09)
      (line-break? value)))

(defn- run-until! [reader mode quote single? flow?]
  #?(:glj
     ;; Keep the ASCII hot loop in one compiled function. Calling the
     ;; JVM-compatible String methods, or even the generic reader decoder,
     ;; once per byte dominates native parser time on ordinary YAML.
     (let [input (aget reader buffer-slot)
           end (aget reader end-slot)]
       (loop [position (aget reader position-slot)
              byte-offset (aget reader byte-offset-slot)
              index (aget reader index-slot)
              column (aget reader column-slot)]
         (if (>= position end)
           (do
             (commit-run! reader position byte-offset index column)
             position)
           (let [first
                 (bit-and
                  0xFF
                  (int
                   (github.com:glojurelang:glojure:pkg:lang.CharAt
                    input position)))
                 packed (if (< first 0x80)
                          (pack first 1)
                          (decode-bytes input position end byte-offset))
                 value (packed-codepoint packed)
                 width (packed-width packed)
                 next-value
                 (when (and (= mode 3)
                            (or (= value (int \:))
                                (= value (int \?))))
                   (let [next-position (+ position width)]
                     (if (>= next-position end)
                       0
                       (bit-and
                        0xFF
                        (int
                         (github.com:glojurelang:glojure:pkg:lang.CharAt
                          input next-position))))))
                 stop?
                 (case mode
                   1 (line-break? value)
                   2 (or (= value 0x20)
                         (= value 0x09)
                         (line-break? value)
                         (= value quote)
                         (and (not single?) (= value (int \\))))
                   3 (or (blank-break-or-zero? value)
                         (and (= value (int \:))
                              (blank-break-or-zero? next-value))
                         (and flow?
                              (or (= value (int \,))
                                  (= value (int \[))
                                  (= value (int \]))
                                  (= value (int \{))
                                  (= value (int \}))
                                  (and (= value (int \:))
                                       (or (= next-value (int \space))
                                           (= next-value (int \,))
                                           (= next-value (int \]))
                                           (= next-value (int \}))))))))]
             (if stop?
               (do
                 (commit-run! reader position byte-offset index column)
                 position)
               (do
                 (when-not (allowed-codepoint? value)
                   (reader-error
                    (str "control characters are not allowed (value: "
                         value ")")
                    byte-offset))
                 (recur (+ position width)
                        (+ byte-offset width)
                        (inc index)
                        (inc column))))))))
     :clj
     (let [end (aget reader end-slot)]
       (loop [position (aget reader position-slot)
              byte-offset (aget reader byte-offset-slot)
              index (aget reader index-slot)
              column (aget reader column-slot)]
         (let [packed (decode-at reader position byte-offset)
               value (packed-codepoint packed)
               width (packed-width packed)
               next-packed
               (when (and (= mode 3)
                          (or (= value (int \:))
                              (= value (int \?))))
                 (decode-at reader
                            (+ position width)
                            (+ byte-offset
                               (utf8-codepoint-width value))))
               next-value (when next-packed
                            (packed-codepoint next-packed))
               stop?
               (case mode
                 1 (line-break? value)
                 2 (or (= value 0x20)
                       (= value 0x09)
                       (line-break? value)
                       (= value quote)
                       (and (not single?) (= value (int \\))))
                 3 (or (blank-break-or-zero? value)
                       (and (= value (int \:))
                            (blank-break-or-zero? next-value))
                       (and flow?
                            (or (= value (int \,))
                                (= value (int \[))
                                (= value (int \]))
                                (= value (int \{))
                                (= value (int \}))
                                (and (= value (int \:))
                                     (or (= next-value (int \space))
                                         (= next-value (int \,))
                                         (= next-value (int \]))
                                         (= next-value (int \}))))))))]
           (if (or (zero? width) stop?)
             (do
               (commit-run! reader position byte-offset index column)
               position)
             (do
               (when-not (allowed-codepoint? value)
                 (reader-error
                  (str "control characters are not allowed (value: "
                       value ")")
                  byte-offset))
               (recur (+ position width)
                      (+ byte-offset (utf8-codepoint-width value))
                      (inc index)
                      (inc column)))))))))

(defn forward-line-run!
  "Advance over a non-line-break scalar/comment segment in one state update."
  [reader]
  (run-until! reader 1 0 false false))

(defn forward-flow-run!
  "Advance over one contiguous non-blank quoted-scalar segment."
  [reader quote single?]
  (run-until! reader 2 quote single? false))

(defn forward-plain-run!
  "Advance over one contiguous non-blank plain-scalar segment."
  [reader flow?]
  (run-until! reader 3 0 false flow?))

(defn forward!
  "Advance by one non-line-break code point and return that code point."
  [reader]
  (let [packed (current-packed reader)
        value (packed-codepoint packed)
        width (packed-width packed)]
    (when (zero? width)
      (reader-error "cannot advance past end of input"
                    (aget reader byte-offset-slot)))
    (when-not (allowed-codepoint? value)
      (reader-error
       (str "control characters are not allowed (value: " value ")")
       (aget reader byte-offset-slot)))
    (aset reader position-slot (+ (aget reader position-slot) width))
    (aset reader byte-offset-slot
          (+ (aget reader byte-offset-slot)
             (utf8-codepoint-width value)))
    (aset reader index-slot (inc (aget reader index-slot)))
    (aset reader column-slot (inc (aget reader column-slot)))
    (aset reader cache-position-slot -1)
    value))

(defn line-break? [value]
  (or (= value 0x0A)
      (= value 0x0D)
      (= value 0x85)
      (= value 0x2028)
      (= value 0x2029)))

(defn codepoint-string [value]
  #?(:clj (String. (Character/toChars value))
     :glj (str (char value))))

(defn slice
  "Return the original input slice between two raw reader positions."
  [reader start end]
  (let [input (aget reader input-slot)]
    #?(:clj (.substring ^String input start end)
       :glj (subs input start end))))

(defn forward-line!
  "Consume one YAML line break and return its normalized string value."
  [reader]
  (let [value (peek-codepoint reader)]
    (when-not (line-break? value)
      (reader-error "expected a line break" (aget reader byte-offset-slot)))
    (if (and (= value 0x0D) (= (peek-at reader 1) 0x0A))
      (do
        (forward! reader)
        (forward! reader)
        ;; forward! counted two columns and indices; a CRLF is two indices in
        ;; go-yaml, but ends on column one of the next line.
        (aset reader line-slot (inc (aget reader line-slot)))
        (aset reader column-slot 1)
        "\n")
      (do
        (forward! reader)
        (aset reader line-slot (inc (aget reader line-slot)))
        (aset reader column-slot 1)
        (if (or (= value 0x2028) (= value 0x2029))
          (codepoint-string value)
          "\n")))))
