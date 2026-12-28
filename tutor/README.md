# The tutor

What Claude is told as the tutor, shared by the app and the notes website so that both behave alike. The
app has its own copy in `Claude.kt`; a unit test fails when the two differ. `{subject}` and `{language}`
are filled in.

The website reads these files from this folder each time it needs them, so a change here counts there at once, even before it
is committed. Keep the file names and the placeholders.

| File | Used by | For |
|---|---|---|
| `typed.md` | the website | the start of the system prompt in a typed chat |
| `learning.md` | both | how to use the subject; follows the start of the prompt |
| `writing.md` | both | how to write on the page "My notes"; follows `learning.md` |
| `notes.md` | both | the system prompt of the separate request that updates the learning notes |

## A question

The system prompt has these parts, in this order, the most changeable last:

1. `typed.md`, `learning.md` and `writing.md`, joined by empty lines
2. the material, one after another: `<material title="…">` text `</material>`. Left out when there is none.
3. `<about_the_learner>` text `</about_the_learner>`, an empty line, `<learning_notes>` text `</learning_notes>`
4. `<my_notes>` text `</my_notes>`

Each tag is on its own line. An empty page is given as `(nothing written)`, `(none yet: this is the first session)` or
`(empty)`. The texts are read fresh for every question, so an edit counts at once.

The app uses `claude-haiku-5-5` with effort `low` and `max_tokens` 8000, streaming, without tools. Parts 2 and 3
end with a cache breakpoint of one hour, part 4 with one of five minutes: the material can be 300,000
characters, and it goes along with every question.

## Writing on "My notes"

Claude writes with tags inside its answer, not with a tool call. That way one request is enough.

- `<note>text</note>`: add the text, trimmed, as a new paragraph at the end. On an empty page it is the whole text.
- `<change><old>words</old><new>words</new></change>`: replace, only when the old words are on the page exactly
  once. Otherwise change nothing and tell the user. Empty new words remove the old ones.
- Take the tags and what is in them out of the shown answer, also while it streams. Carry each one out as soon as
  its closing tag has arrived. One that never closes is dropped.
- Keep the answer **with** its tags in the conversation that is sent back to Claude. Without them it learns from
  its own earlier answers that saying "written down" is enough.
- If nothing is left of the answer, show a short confirmation.

## Learning notes

After a session, one more request: system prompt `notes.md`, no other parts, and this as the user's message:

    <current_notes>
    text, or (none yet)
    </current_notes>

    <about_the_learner>
    text
    </about_the_learner>

    <session date="2026-12-28">
    Learner: question
    Tutor: answer, without the tags

    Learner: …
    </session>

    Write the updated notes.

The answer replaces the page "Learning notes", up to 12,000 characters. The questions are kept until that has
worked, at most the last 80, each question and answer up to 1,500 characters. If the page was changed while Claude
was writing, the request is made again from the changed page, so an edit is never overwritten.
