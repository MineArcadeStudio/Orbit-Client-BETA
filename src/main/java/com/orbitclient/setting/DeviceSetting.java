package com.orbitclient.setting;

import com.google.gson.JsonElement;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * A choice of audio device, from a list that changes as devices are plugged in or out. A saved device that isn't
 * plugged in stays chosen (and listed), so it comes back when it's plugged in again; until then the default is used.
 */
public class DeviceSetting extends ModeSetting {
	private final Supplier<List<String>> devices;

	public DeviceSetting(String name, String defaultValue, Supplier<List<String>> devices) {
		super(name, defaultValue, defaultValue);
		this.devices = devices;
	}

	@Override
	public List<String> getModes() {
		List<String> list = devices.get();
		if (list.contains(get())) return list;
		List<String> withSaved = new ArrayList<>(list);
		withSaved.add(get());
		return withSaved;
	}

	/**
	 * A short name to show: Windows calls devices "Headset Microphone (Realtek(R) Audio)", so the part before the
	 * brackets, unless another device starts the same ("Microphone (Iriun Webcam)", "Microphone (2- fifine
	 * Microphone)"): then what's in the brackets.
	 */
	public String display(String device) {
		int open = device.indexOf(" (");
		if (open <= 0 || !device.endsWith(")")) return device;
		String base = device.substring(0, open);
		long same = devices.get().stream().filter(d -> d.startsWith(base + " (")).count();
		String shown = same <= 1 ? base : device.substring(open + 2, device.length() - 1).replaceFirst("^\\d+- ", "");
		// The row already says Microphone: "Headset Microphone" shows as "Headset".
		String trimmed = shown.replaceFirst(" Microphone$", "");
		return trimmed.isBlank() ? shown : trimmed;
	}

	@Override
	public void load(JsonElement element) {
		if (element.isJsonPrimitive() && !element.getAsString().isBlank()) set(element.getAsString());
	}
}
