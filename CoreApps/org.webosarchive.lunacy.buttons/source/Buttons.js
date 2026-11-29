/**
 * Lunacy x86's Buttons: WebDroid x86's button remapper, and the drivers installed for this
 * device's hardware.
 *
 * "Add a Button" asks the hardware helper to catch the next press of any hardware button
 * (palm://org.webosarchive.lunacy/hardware/captureButton): the Windows key, rotation lock,
 * volume, a keyboard's or a remote's keys - whatever the device has, which differs from one
 * device to the next. The person names it and picks what it does: an Android key (Home,
 * Back, volume...), which Android then sends for it everywhere, or a webOS action (rotation
 * lock), which Lunacy carries out. Buttons not listed keep doing what they always did.
 *
 * Drivers come from Preware's WebDroid x86 Drivers feed; the list shows what the helper
 * installed and anything it refused.
 */
enyo.kind({
	name: "Buttons",
	kind: "VFlexBox",
	components: [
		{kind: "Toolbar", className: "enyo-toolbar-light accounts-header", pack: "center", components: [
			{kind: "Image", src: "images/buttons_48x48.png"},
			{kind: "Control", content: $L("Buttons")}
		]},
		{className: "accounts-header-shadow"},
		{kind: "Scroller", flex: 1, components: [
			{kind: "Control", className: "box-center enyo-bg", components: [
				{name: "loading", kind: "HFlexBox", pack: "center", align: "center", components: [
					{kind: "Spinner", name: "spinner"},
					{content: $L("Loading...")}
				]},
				{name: "unavailable", showing: false, className: "accounts-body-text",
					content: $L("This device has no WebDroid x86 hardware helper, so its buttons and drivers can't be changed here.")},
				{name: "main", showing: false, components: [
					{kind: "RowGroup", name: "buttonsGroup", className: "accounts-group", caption: $L("Buttons"), components: []},
					{name: "noButtons", className: "accounts-body-text", content: $L("No buttons changed yet.")},
					{kind: "Button", className: "enyo-button accounts-btn", caption: $L("Add a Button"), onclick: "startCapture"},
					{className: "accounts-body-text", content: $L("Tap Add a Button, then press any hardware button to give it a job. Buttons not listed here keep doing what they always did.")},
					{kind: "RowGroup", name: "driversGroup", className: "accounts-group", caption: $L("Drivers"), style: "margin-top: 24px;", components: []},
					{name: "noDrivers", className: "accounts-body-text", content: $L("No drivers installed.")},
					{kind: "Button", className: "enyo-button accounts-btn", caption: $L("Find Drivers in Preware"), onclick: "openPreware"},
					{name: "prewareText", className: "accounts-body-text", content: $L("Drivers for this device's hardware come from the WebDroid x86 Drivers feed in Preware.")}
				]}
			]}
		]},
		{kind: "ModalDialog", name: "dialog", lazy: false, caption: $L("Press a Button"), components: [
			{name: "waitView", components: [
				{kind: "HFlexBox", align: "center", className: "buttons-dialog-text", components: [
					{kind: "Spinner", name: "captureSpinner"},
					{name: "waitText", flex: 1, content: $L("Press the button you want to change.")}
				]},
				{kind: "Button", caption: $L("Cancel"), onclick: "closeDialog"}
			]},
			{name: "editView", showing: false, components: [
				{name: "buttonText", className: "buttons-dialog-text"},
				{kind: "RowGroup", caption: $L("Name"), components: [
					{kind: "Input", name: "label", hint: $L("What you call this button"), autoCapitalize: "title"}
				]},
				{kind: "RowGroup", caption: $L("Does"), components: [
					{kind: "ListSelector", name: "action", value: "HOME", items: []}
				]},
				{name: "editError", className: "accounts-body-text", showing: false},
				{kind: "HFlexBox", className: "buttons-dialog-row", components: [
					{kind: "Button", flex: 1, caption: $L("Cancel"), onclick: "closeDialog"},
					{kind: "Button", flex: 1, name: "saveButton", className: "enyo-button-affirmative", caption: $L("Save"), onclick: "save"}
				]},
				{kind: "Button", name: "removeButton", className: "enyo-button-negative buttons-dialog-row", caption: $L("Put Back as It Was"), onclick: "removeIt"}
			]}
		]},
		{kind: "PalmService", service: "palm://org.webosarchive.lunacy/", components: [
			{name: "status", method: "hardware/status", onResponse: "gotStatus"},
			{name: "actions", method: "hardware/actions", onResponse: "gotActions"},
			{name: "listButtons", method: "hardware/listButtons", onResponse: "gotButtons"},
			{name: "drivers", method: "hardware/drivers", onResponse: "gotDrivers"},
			{name: "capture", method: "hardware/captureButton", onResponse: "captured"},
			{name: "assign", method: "hardware/assignButton", onResponse: "saved"},
			{name: "remove", method: "hardware/removeButton", onResponse: "saved"}
		]},
		{kind: "PalmService", name: "openApp", service: "palm://com.palm.applicationManager/", method: "open", onResponse: "openedPreware"}
	],
	create: function() {
		this.inherited(arguments);
		this.$.spinner.show();
		this.actionNames = {};
		this.$.status.call({});
	},
	gotStatus: function(inSender, r) {
		this.$.spinner.hide();
		this.$.loading.hide();
		if (!r || !r.available) {
			this.$.unavailable.show();
			return;
		}
		this.$.main.show();
		this.$.actions.call({});
		this.$.drivers.call({});
	},
	gotActions: function(inSender, r) {
		var items = [];
		var actions = (r && r.actions) || [];
		for (var i = 0; i < actions.length; i++) {
			var a = actions[i];
			this.actionNames[a.id] = a.label;
			var group = a.group == "webOS" ? " (" + $L("webOS") + ")" : "";
			items.push({caption: a.label + group, value: a.id});
		}
		this.$.action.setItems(items);
		this.$.listButtons.call({});
	},

	// ---- the list ----

	gotButtons: function(inSender, r) {
		this.showButtons((r && r.buttons) || []);
	},
	showButtons: function(buttons) {
		this.buttons = buttons;
		this.$.buttonsGroup.destroyControls();
		for (var i = 0; i < buttons.length; i++) {
			var b = buttons[i];
			this.$.buttonsGroup.createComponent({kind: "Item", layoutKind: "HFlexLayout", align: "center", onclick: "editButton", index: i, components: [
				{flex: 1, components: [
					{content: enyo.string.escapeHtml(b.label || b.keyName)},
					{content: enyo.string.escapeHtml(b.device || ""), className: "buttons-device"}
				]},
				{content: enyo.string.escapeHtml(b.actionLabel || b.action), className: "buttons-action"}
			]}, {owner: this});
		}
		this.$.buttonsGroup.setShowing(buttons.length > 0);
		this.$.noButtons.setShowing(buttons.length == 0);
		this.$.buttonsGroup.render();
	},
	gotDrivers: function(inSender, r) {
		var drivers = (r && r.drivers) || [];
		this.$.driversGroup.destroyControls();
		var states = {installed: $L("Installed"), restart: $L("Restart to finish"), removed: $L("Removed, restart to finish"),
			refused: $L("Refused"), failed: $L("Didn't work")};
		var shown = 0;
		for (var i = 0; i < drivers.length; i++) {
			var d = drivers[i];
			var state = states[d.state] || d.state;
			var about = [d.category, d.hardware].filter(function(s) { return !!s; }).join(" - ");
			var detail = d.version + (d.message ? " - " + d.message : "");
			this.$.driversGroup.createComponent({kind: "Item", tapHighlight: false, layoutKind: "HFlexLayout", align: "center", components: [
				{flex: 1, components: [
					{content: enyo.string.escapeHtml(d.name || d.id)},
					{content: enyo.string.escapeHtml(about), className: "buttons-device", showing: !!about},
					{content: enyo.string.escapeHtml(detail), className: "buttons-device"}
				]},
				{content: state, className: "buttons-action"}
			]}, {owner: this});
			shown++;
		}
		this.$.driversGroup.setShowing(shown > 0);
		this.$.noDrivers.setShowing(shown == 0);
		this.$.driversGroup.render();
	},

	// ---- adding and changing a button ----

	startCapture: function() {
		this.current = null;
		this.$.dialog.openAtCenter();
		this.$.dialog.setCaption($L("Press a Button"));
		this.$.waitView.show();
		this.$.editView.hide();
		this.$.waitText.setContent($L("Press the button you want to change."));
		this.$.captureSpinner.show();
		this.capturing = true;
		this.$.capture.call({});
	},
	captured: function(inSender, r) {
		if (!this.capturing) return;
		this.capturing = false;
		this.$.captureSpinner.hide();
		if (!r || !r.returnValue || !r.button) {
			this.$.waitText.setContent(r && r.errorCode == -3 ? $L("No button was pressed.") : $L("The button couldn't be read: ") + ((r && r.errorText) || ""));
			return;
		}
		this.edit(r.button, !!r.button.action);
	},
	editButton: function(inSender) {
		var b = this.buttons[inSender.index];
		if (!b) return;
		this.$.dialog.openAtCenter();
		this.edit(b, true);
	},
	edit: function(b, existing) {
		this.current = b;
		this.$.dialog.setCaption(existing ? (b.label || b.keyName) : $L("New Button"));
		this.$.waitView.hide();
		this.$.editView.show();
		this.$.editError.hide();
		var what = b.keyName + (b.device ? " " + $L("on") + " " + b.device : "");
		this.$.buttonText.setContent(enyo.string.escapeHtml(what));
		this.$.label.setValue(b.label || b.keyName || "");
		this.$.action.setValue(b.action || "HOME");
		this.$.removeButton.setShowing(existing);
	},
	save: function() {
		if (!this.current) return;
		this.$.saveButton.setDisabled(true);
		this.$.assign.call({button: this.current, action: this.$.action.getValue(), label: this.$.label.getValue()});
	},
	removeIt: function() {
		if (!this.current) return;
		this.$.remove.call({button: this.current});
	},
	saved: function(inSender, r) {
		this.$.saveButton.setDisabled(false);
		if (!r || !r.returnValue) {
			this.$.editError.setContent((r && r.errorText) || $L("That didn't work."));
			this.$.editError.show();
			return;
		}
		this.showButtons(r.buttons || []);
		this.closeDialog();
	},
	closeDialog: function() {
		// A capture that is still waiting runs out by itself; its answer is then ignored.
		this.capturing = false;
		this.$.dialog.close();
	},

	// ---- drivers ----

	openPreware: function() {
		this.$.openApp.call({id: "org.webosinternals.preware"});
	},
	openedPreware: function(inSender, r) {
		if (!r || !r.returnValue) {
			this.$.prewareText.setContent($L("Preware isn't installed. It comes with WebDroid x86, so it may have been removed."));
		}
	}
});
