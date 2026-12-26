"""Train a CTC recognizer for a single printed Latin word cropped to its ink.
Inputs are synthetic text rendered with fonts supplied by the operator. No documents or network.
"""
import argparse
import functools
import io
import math
import random
import string
import time
from pathlib import Path

import numpy as np
from PIL import Image, ImageFont, ImageDraw, ImageFilter
import torch
from torch import nn

HEIGHT, WIDTH = 20, 161
ALPHABET = string.ascii_lowercase + string.ascii_uppercase + string.digits + ".,:;!?()-'\"/+=%&[]"
TIDS = {char: i + 1 for i, char in enumerate(ALPHABET)}
LETTERS = "etaoinshrdlucmfwypvbgkjqxz"
PUNCTUATION = ".,:;!?()-'\"/+=%&[]"
REFINE = False


@functools.lru_cache(maxsize=400)
def get_font(path, size):
    return ImageFont.truetype(io.BytesIO(font_bytes(path)), size, layout_engine=ImageFont.Layout.BASIC)


@functools.lru_cache(maxsize=128)
def font_bytes(path):
    return Path(path).read_bytes()


def word():
    if REFINE and random.random() < .21:
        # Ascender-free words are ambiguous in a tight crop. Also cover connected f glyphs.
        if random.random() < .55:
            return ''.join(random.choices('acemnorsuvwxz', k=random.randint(2, 6)))
        if random.random() < .2:
            return random.choice(['a', 'A', 'I', 'x', 'y', 'n', 'o', 'u'])
        return (''.join(random.choices(LETTERS, k=random.randint(0, 4)))
                + random.choice(['fi', 'fl', 'ffi', 'ff', 'ft', 'tt', 'rn', 'll'])
                + ''.join(random.choices(LETTERS, k=random.randint(0, 4))))
    n = random.randint(2, 10)
    mode = random.random()
    if mode < 0.72:
        alphabet = string.ascii_lowercase + LETTERS[:13] * 2
        s = ''.join(random.choices(alphabet, k=n))
        if random.random() < .22:
            s = s.capitalize()
    elif mode < .83:
        s = ''.join(random.choices(string.ascii_uppercase, k=random.randint(2, 7)))
    elif mode < .92:
        s = ''.join(random.choices(string.digits, k=random.randint(1, 8)))
    else:
        s = ''.join(random.choices(string.ascii_letters + string.digits, k=random.randint(1, 7)))
    if random.random() < .20:
        s += random.choice('.,;:?!")].,')
    if random.random() < .075:
        s = random.choice('(["') + s
    if len(s) > 2 and random.random() < .14:
        i = random.randint(1, len(s)-1)
        s = s[:i] + random.choice(PUNCTUATION) + s[i:]
    return s


def render(fonts, text):
    font = get_font(random.choice(fonts), random.choice([16, 18, 20, 22, 24, 26, 27, 28, 30, 32, 36, 42, 48]))
    img = Image.new("L", (520, 84))
    if REFINE and random.random() < .72:
        text = text.replace('fi', 'ﬁ').replace('fl', 'ﬂ')
    ImageDraw.Draw(img).text((8, 6), text, font=font, fill=255)
    if random.random() < .16:
        img = img.filter(ImageFilter.GaussianBlur(random.uniform(.25, .83)))
    box = img.point(MASK).getbbox()
    if box is None:
        return None
    left, top, right, bottom = box
    top += random.choice([0] * 10 + [-1, -1, 1])
    bottom += random.choice([0] * 10 + [-1, 1, 1])
    img = img.crop((left, top, right, bottom))
    new_width = round(img.width * HEIGHT / img.height * random.uniform(.91, 1.09))
    if new_width > WIDTH - 12 or new_width < 3:
        return None
    small = img.resize((new_width, HEIGHT), random.choice([Image.Resampling.BILINEAR, Image.Resampling.BICUBIC]))
    out = np.zeros((HEIGHT, WIDTH), dtype=np.uint8)
    start = random.randint(4, 9)
    if random.random() < .15:
        start += random.randint(0, WIDTH - start - new_width)
    out[:, start:start+new_width] = np.asarray(small)
    return out


MASK = [0] * 100 + [255] * 156


def dataset(fonts, size):
    inputs = np.zeros((size, HEIGHT, WIDTH), dtype=np.uint8)
    targets = np.zeros((size, 16), dtype=np.int64)
    lengths = np.zeros(size, dtype=np.int64)
    i = 0
    while i < size:
        text = word()
        sample = render(fonts, text)
        if sample is not None:
            inputs[i] = sample
            targets[i, :len(text)] = [TIDS[c] for c in text]
            lengths[i] = len(text)
            i += 1
    return tuple(torch.from_numpy(arr) for arr in (inputs, targets, lengths))


def network():
    layers = []
    incoming = HEIGHT
    for out, kernel, stride in [(64, 5, 1), (64, 5, 2), (64, 3, 1), (64, 3, 1), (80, 3, 1), (80, 3, 1), (96, 3, 1)]:
        layers.extend([nn.Conv1d(incoming, out, kernel, stride, kernel//2, bias=False),
                       nn.BatchNorm1d(out), nn.ReLU()])
        incoming = out
    layers.append(nn.Conv1d(incoming, len(ALPHABET)+1, 1))
    return nn.Sequential(*layers)


@torch.no_grad()
def score(net, data):
    net.eval()
    x, y, lengths = data
    correct = confident = accepted = 0
    example = ""
    for start in range(0, len(x), 64):
        out = net(x[start:start+64].float() / 255.).softmax(1)
        conf, preds = out.max(1)
        for j, pred in enumerate(preds.tolist()):
            i = start + j
            act = [k for k, t in enumerate(pred) if t and (k == 0 or pred[k - 1] != t)]
            ids = [pred[k] for k in act]
            if not ids:
                continue
            expected = y[i, :lengths[i]].tolist()
            exact = expected == ids
            correct += exact
            if all(conf[j, k].item() > .92 for k in act):
                accepted += 1
                confident += exact
            def decode(ns): return "".join(ALPHABET[n-1] for n in ns)
            if len(example) < 85:
                example += decode(expected) + '>' + decode(ids) + ' '
    net.train()
    return f'word={correct/len(x):.3f} high={confident/max(1,accepted):.4f}/{accepted/len(x):.2%} {example}'


def main():
    global REFINE
    parser = argparse.ArgumentParser()
    parser.add_argument("--fonts", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--steps", type=int, default=12000)
    parser.add_argument("--threads", type=int, default=5)
    parser.add_argument("--resume", type=Path)
    args = parser.parse_args()
    REFINE = bool(args.resume)
    torch.set_num_threads(args.threads)
    random.seed(71)
    torch.manual_seed(71)
    fonts = [line.strip() for line in args.fonts.read_text(encoding='utf-8-sig').splitlines() if line.strip()]
    if not fonts:
        parser.error("provide at least one usable TrueType font path")
    print(f'{len(fonts)} fonts, {torch.get_num_threads()} threads', flush=True)
    model = network()
    if args.resume:
        model.load_state_dict(torch.load(args.resume, weights_only=True))
    optimizer = torch.optim.AdamW(model.parameters(), lr=.002, weight_decay=.001)
    criterion = nn.CTCLoss(zero_infinity=True)
    check = dataset(fonts, 640)
    start = time.perf_counter()
    data = dataset(fonts, 28000)
    print(f'training from {time.perf_counter()-start:.1f}s', flush=True)
    batch = 64
    input_lengths = torch.full((batch,), (WIDTH+1)//2)
    for step in range(1, args.steps + 1):
        if step % 500 == 0:
            # Replace a rotating subset with new fonts, glyph sequences and distortions.
            pos = ((step // 500) % 4) * 7000
            for x, replacement in zip(data, dataset(fonts, 7000)):
                x[pos:pos+7000] = replacement
        ids = torch.randint(0, len(data[0]), (batch,))
        x, y, target_lengths = [values.index_select(0, ids) for values in data]
        x = x.float().div_(255)
        x.mul_(torch.rand((batch,1,1)) * .22 + .82)
        if random.random() < .3:
            x.add_(torch.randn_like(x) * .036)
        x.clamp_(0, 1)
        lr = (.00009 + (.0009 if args.resume else .0022) * (.5 + .5*math.cos(math.pi*step/args.steps)))
        optimizer.param_groups[0]['lr'] = lr
        optimizer.zero_grad(set_to_none=True)
        output = model(x).log_softmax(1).permute(2, 0, 1)
        loss = criterion(output, y, input_lengths, target_lengths)
        loss.backward()
        nn.utils.clip_grad_norm_(model.parameters(), 5)
        optimizer.step()
        if step in (1, 50, 150) or step % 250 == 0 or step == args.steps:
            print(f'{step} t={time.perf_counter()-start:.1f}s lr={lr:.5f} loss={loss.item():.3f} {score(model,check)}', flush=True)
            path = args.out.with_suffix('.tmp')
            torch.save(model.state_dict(), path)
            path.replace(args.out)


if __name__ == "__main__":
    main()
