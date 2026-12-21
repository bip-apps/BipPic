# Bip Experience 2.0 — common design language (Stage 3)

Private by design, familiar across devices, calm to use. The owner-approved design direction retains separate product identities and native interfaces. No shared runtime dependency between repositories.

| Semantic role | BipPic | BipPlay | Bip Home |
| --- | --- | --- | --- |
| Primary action | #8AB4FF blue | #4EE9FA cyan | #FFD54F gold |
| Primary ink on bright action | #0B0F14 | #04222A | #0B0F14 |
| Main background | #0B0F14 (TV #070B12) | #0A1022 | #0B0F14 |
| Main text | #E8EDF3 | #F0F3FA | #E8EDF3 |
| Positive evidence only | #7DD3A8 | #7DD3A8 (reserved) | #7DD3A8 |
| Attention | #F2B35B amber | #FFB86B warm | #FFB86B warm |
| Failure | #FF8A80 | #FF8A80 | #FF8A80 |
| Remote/keyboard focus | #FFD54F gold + dark gap | #FFD54F gold + dark gap | visible gold outline |

- Keep existing logos, media, content policy and local-server behavior. No external fonts, tracking, new permissions, or new services.
- Common geometry: spacing near 8/13/21; radii near 8/13/21; preserve smaller gaps for media layouts. Rounded action, card and dialog geometry follows existing native design.
- Selected navigation uses the app's primary accent, with dark ink on bright fills and a distinct active state. Voice/keyboard focus and navigation selection are different states. Gold focus does not mean an operation succeeded.
- Use headings and meaningful labels. Aim for at least 48 dp Android touch targets / 48 CSS px server controls. Test font size up to 200%, narrow screens and D-pad navigation. No claim of complete accessibility until rendered and tested.
- On TV use readable titles/metadata and a visible dark gap around the gold focus ring. Do not adapt TV by scaling a phone layout blindly.
- Backup, sharing and connection status must describe current evidence and next actions. Color is supplementary; an OK label is not a restore guarantee.

Stage 3 changes only presentation and navigation accessibility. Do not merge or deploy based on this document alone. Stage 2 device acceptance and Stage 3 visual qualification are required.

## BipPic review checklist

- Phone: Photos/Search/Memories/Albums/Family retain navigation and active state; titles wrap at narrow widths; settings opens via its labeled 48dp control.
- Selected and unselected navigation, form fields, system dialogs and status text remain legible; no default off-brand Material colors in the changed roles.
- Preserve Manrope/Inter and Golden-ratio spacing, photo density and viewer position.
- TV: check blue primary actions, focused tiles over bright and dark photos, all slideshow/Settings controls, and previous focus restoration.
- Before release: screenshots on a phone at normal and 200% text, a tablet/foldable and actual TV; TalkBack and D-pad tests.
