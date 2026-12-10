"""
Packs one language's words and word pairs into the file the keyboard loads as it is (assets/lex_<lang>.bin):
the words sorted as the keyboard compares them (UTF-16 order), their counts, their forms without diacritics sorted
and the form of each word, and the pairs by the sorted ids. Loading then only reads the arrays and merges the languages,
with no sorting and no hash table.

    python3 pack.py <lang> <words file> <pairs file> <out dir>

The words file is a list in rank order: int32 count, then for each word a byte length, its UTF-8 bytes and an int32
count; the pairs file is int32 count, then int64 entries (rank id1 << 44 | rank id2 << 24 | count), as build.py writes them.

lex_<lang>.bin, little endian:
    int32 magic 'LEX1', int32 N, N x (u8 length, UTF-8), N x int32 count,
    int32 P, P x forms without diacritics (u8 0 then int32 id of the word spelled the same, or u8 length and UTF-8),
    N x int32 form index,
    int32 M, M x int64 (id1 << 44 | id2 << 24 | count), sorted
"""
import struct
import sys
import unicodedata

MAGIC = 0x3158454C


def strip(s):
    """The word without diacritics, as Dictionary.strip makes it (NFD, marks removed)."""
    if all(ord(c) < 128 for c in s):
        return s
    return ''.join(c for c in unicodedata.normalize('NFD', s) if not unicodedata.category(c).startswith('M'))


def java_order(s):
    """Java compares strings by UTF-16 code units."""
    return s.encode('utf-16-be')


def read_ranked(words_path, pairs_path):
    b = open(words_path, 'rb').read()
    n = struct.unpack_from('<i', b, 0)[0]
    o = 4
    words = []
    for _ in range(n):
        ln = b[o]
        w = b[o + 1:o + 1 + ln].decode('utf-8')
        f = struct.unpack_from('<i', b, o + 1 + ln)[0]
        o += 5 + ln
        words.append((w, f))
    bb = open(pairs_path, 'rb').read()
    m = struct.unpack_from('<i', bb, 0)[0]
    pairs = struct.unpack_from('<%dq' % m, bb, 4)
    return words, pairs


def read_lex(path):
    """A packed file back as (words, counts, pairs as (first word, second word, count))."""
    b = open(path, 'rb').read()
    magic, n = struct.unpack_from('<ii', b, 0)
    assert magic == MAGIC
    o = 8
    words = []
    for _ in range(n):
        ln = b[o]
        words.append(b[o + 1:o + 1 + ln].decode('utf-8'))
        o += 1 + ln
    freq = list(struct.unpack_from('<%di' % n, b, o))
    o += 4 * n
    p = struct.unpack_from('<i', b, o)[0]
    o += 4
    for _ in range(p):
        ln = b[o]
        o += 5 if ln == 0 else 1 + ln
    o += 4 * n
    m = struct.unpack_from('<i', b, o)[0]
    pairs = [(words[v >> 44], words[(v >> 24) & 0xfffff], v & 0xffffff) for v in struct.unpack_from('<%dq' % m, b, o + 4)]
    return words, freq, pairs


def write_lex(path, ranked, pairs):
    order = sorted(range(len(ranked)), key=lambda i: java_order(ranked[i][0]))
    new_id = [0] * len(ranked)
    for pos, i in enumerate(order):
        new_id[i] = pos
    words = [ranked[i][0] for i in order]
    freq = [ranked[i][1] for i in order]
    plains = [strip(w) for w in words]
    keys = sorted(set(plains), key=java_order)
    key_id = {k: i for i, k in enumerate(keys)}
    packed = []
    for v in pairs:
        i1 = v >> 44
        i2 = (v >> 24) & 0xfffff
        c = v & 0xffffff
        packed.append((new_id[i1] << 44) | (new_id[i2] << 24) | c)
    packed.sort()
    with open(path, 'wb') as f:
        f.write(struct.pack('<ii', MAGIC, len(words)))
        for w in words:
            wb = w.encode('utf-8')
            assert len(wb) < 256
            f.write(bytes([len(wb)]) + wb)
        f.write(struct.pack('<%di' % len(freq), *freq))
        f.write(struct.pack('<i', len(keys)))
        word_id = {w: i for i, w in enumerate(words)}
        for k in keys:
            # a form that is also a word is that word: the keyboard keeps one string for both
            if k in word_id:
                f.write(b'\x00' + struct.pack('<i', word_id[k]))
            else:
                kb = k.encode('utf-8')
                assert 0 < len(kb) < 256
                f.write(bytes([len(kb)]) + kb)
        f.write(struct.pack('<%di' % len(plains), *[key_id[p] for p in plains]))
        f.write(struct.pack('<i', len(packed)))
        f.write(struct.pack('<%dq' % len(packed), *packed))
    return len(words), len(keys), len(packed)


if __name__ == '__main__':
    lang, words_path, pairs_path, out_dir = sys.argv[1:5]
    ranked, pairs = read_ranked(words_path, pairs_path)
    print(lang, *write_lex(f'{out_dir}/lex_{lang}.bin', ranked, pairs))
