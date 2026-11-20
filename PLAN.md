# SwipePhotoCleaner

## Product decisions

An English-language Android photo organizer for the user's Samsung / Android 17 setup. Folder names retain their actual spelling and language. The primary collection is the accessible, locally indexed gallery. Reflect limited access accurately. System dialogs can follow the device language. Use Kotlin, Jetpack Compose, Room for durable decisions and MediaStore for supported media operations.

### Six screens

| Screen | Purpose |
| --- | --- |
| Home | Style C. One card per saved left/right folder pair and a built-in Keep / Trash mode. Enter sorting or review pending items. |
| Sort | Resting state shows the complete photo and a discreet close control. Up browses next, down browses previous. Neither action flags or hides anything. |
| Review | Style A. A three-column gallery for one destination or Pending trash. Tap to preview. Select or long-press to begin multi-select. Blue corner checks and batch actions appear in selection mode. |
| Pair editor | Create or edit the two destinations and their individual source visibility. Pick an existing path or specify a new folder. |
| Settings | Manage global source exclusions directly. |
| Photo preview | Inspect one pending photo at full size and return to the same review position and selection. |

### Sorting, exclusions and persistence

- A completed horizontal swipe queues a photo for the destination and advances. Offer immediate Undo. Save decisions after each completed gesture and resume at the last viewed item for that pair. Vertically browsed photos remain available. Swapping the two sides preserves the pair's progress.
- Show a translucent destination treatment across the entire displayed photo during a horizontal drag. The icon and name follow the photo. Dragging back cancels. On a committed release the photo, icon and name slide and fade together over the incoming photo. Use restrained motion, readable contrast and subtle shading. Keep the resting image free of arrows, counters and persistent destination labels. Keep vertical navigation independent. Use platform motion behavior without a dedicated animation setting.
- Each real destination has one shared pending list across pairs. A photo has at most one pending folder or trash decision. Keep pending items out of other sorting streams until resolved. Removing a pending decision makes the item eligible again subject to the current filters.
- Exclude both active destinations as sources by default. A pair may enable source visibility per destination. Global exclusions include descendants and take precedence. All excluded folders remain selectable as destinations. Avoid assigning an item to its current location.
- Keep / Trash uses left for Trash and right for Keep. Keep records review in this mode alone and leaves the photo available for folder sorting. Trash queues for review. Preserve both modes across exit and restart.

### Review and execution

- Support Select all, changing a pending destination and removing items from the list. Only checked items enter a batch. Unchecked items remain pending.
- For moves show the count and actual destination path before execution. Obtain any required Android consent. Create a new destination on the first confirmed move. Move on the same storage volume via MediaStore without rewriting image bytes or copying and deleting. Unsupported moves stay pending with an explanation.
- In a name collision preserve the existing file. Append the original capture date/time to the incoming base name, with pre-move last-modified time as fallback, retain its extension, and use an additional numeric suffix for remaining collisions. Verify actual destination and content. Distinguish embedded capture time from filesystem and gallery timestamps.
- Use the Android system trash request for eligible local images, with system confirmation and system-managed retention. Device cancellation preserves the queue and selection. No permanent deletion API or fallback.
- Reconcile interrupted operations per item. A retry must not duplicate completed work or silently discard an item. Show counts for completed and pending items and explain actionable failures.

## Proposed layouts for discussion

These details are proposals for the other five screens. The screen purposes and behavior above are the baseline.

1. **Home.** Header: SwipePhotoCleaner, Settings. In Folder pairs, show two destination previews in one card, each with its own pending count and tap target to open Review. A single Start sorting or Continue resumes that pair. New pair sits by the section heading. Keep / Trash has its own Continue or Start sorting action and Pending trash entry. With no pairs, show New pair and keep Keep / Trash usable.
2. **Pair editor.** New pair or Edit pair. Two rows, Left swipe and Right swipe, show folder name and full path. Each has Show photos from this folder, initially off. The folder picker sheet supports existing paths and New folder. Save pair becomes available once two distinct destinations are valid. An exclusion note explains any disabled visibility switch. Changing one destination leaves existing pending assignments attached to their original destination. Preserve access to any nonempty queue after edits (a conditional Pending folders entry on Home can reuse Review).
3. **Review.** Use the destination name and a pending count in the header, with Select at the trailing edge. With selections, show the count, Select all and a contextual Move (N) or Move to trash (N). Secondary menu actions include Change destination and Remove from list when applicable. An empty queue reads No pending photos. Preserve selection on a cancelled confirmation.
4. **Photo preview.** Enter from a thumbnail. Show the complete image and a Back control. Allow zoom for inspecting detail. Return to the same grid position. Open preview from browse mode; taps in selection mode toggle the item. Preview never classifies photos.
5. **Settings.** Excluded folders shows full paths and Add folder. The short helper reads “Photos in these folders and their subfolders are hidden from sorting. You can still choose them as destinations.” Remove exclusion applies to the rule only. When access is limited or denied, show Photo access and Manage access.

## Delivery checkpoints

1. Agree remaining layout details and record corrections.
2. Build the Android project, local decision storage and media operation layer. Exercise moves, trash and cancellation with disposable media.
3. Implement the six screens and both sorting modes, including continuation and correcting pending decisions.
4. Check normal, empty, denied/partial access, duplicate names, missing source, partial batch and interrupted states. Test vertical browsing, diagonal drags, cancelled gestures, zoom, system Back, long folder names and selection restoration. Compare file bytes and available date fields before and after a move. Report the actual scope of checks for Samsung Motion Photos and vendor Gallery behavior.
5. Capture and inspect representative screenshots with the manual workflow. Validate gesture behavior during execution. Build and verify the installable APK through the manual APK workflow when ready.
