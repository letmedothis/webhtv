package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
)

func TestRelayCommandSnapshotKeepsDeliveryState(t *testing.T) {
	relay := &relayState{commands: map[string]*command{}, queues: map[string][]string{}}
	queued := relay.enqueueCommand("group", "device", "play", map[string]any{"url": "media"}, "")
	if queued.Status != "queued" {
		t.Fatalf("initial status = %q", queued.Status)
	}
	delivery := relay.nextQueuedCommand("device")
	if delivery == nil || delivery.ID != queued.ID || queued.Status != "queued" {
		t.Fatalf("invalid delivery or changed queued response: %+v, %+v", delivery, queued)
	}
	var concurrent sync.WaitGroup
	concurrent.Add(2)
	go func() {
		defer concurrent.Done()
		relay.applyWSCommandResult("device", delivery.ID, map[string]any{"ok": true})
	}()
	go func() {
		defer concurrent.Done()
		if _, err := json.Marshal(delivery); err != nil {
			t.Error(err)
		}
	}()
	concurrent.Wait()
	relay.requeueUndelivered(delivery.ID)
	if delivery.Status != "delivered" || delivery.Result != nil {
		t.Fatalf("delivery response changed: %+v", delivery)
	}
	if cmd := relay.commands[delivery.ID]; cmd.Status != "done" || cmd.Result["ok"] != true {
		t.Fatalf("completion was overwritten: %+v", cmd)
	}
	if cmd := relay.nextQueuedCommand("device"); cmd != nil {
		t.Fatalf("completed command was queued again: %+v", cmd)
	}
}

func TestRelayRestoreCommandUsesExportedParts(t *testing.T) {
	previous := state
	state = &relayState{
		devices: map[string]*device{}, commands: map[string]*command{}, queues: map[string][]string{},
		syncs: map[string]*syncTask{}, parts: map[string]*syncPart{},
	}
	t.Cleanup(func() { state = previous })
	const token = "device-test-token"
	newRequest := func(method, body string) *http.Request {
		r := httptest.NewRequest(method, "https://relay.example", strings.NewReader(body))
		r.Header.Set("X-Device-Token", token)
		return r
	}
	source := deriveID("dev", "https://relay.example", token)
	state.syncs["sync"] = &syncTask{ID: "sync", SourceDeviceID: source, TargetDeviceID: "target", Parts: map[string]map[string]any{}}
	upload := func(part string) {
		t.Helper()
		if err := uploadSyncPart(httptest.NewRecorder(), newRequest(http.MethodPut, "part data"), "sync", part); err != nil {
			t.Fatal(err)
		}
	}
	upload("backup")
	if err := exportComplete(httptest.NewRecorder(), newRequest(http.MethodPost, "{}"), "sync"); err != nil {
		t.Fatal(err)
	}
	upload("manifest")
	cmd := state.nextQueuedCommand("target")
	if cmd == nil || cmd.ID != state.syncs["sync"].RestoreCommandID {
		t.Fatalf("missing restore command: %+v", cmd)
	}
	parts := cmd.Payload["parts"].(map[string]map[string]any)
	downloads := cmd.Payload["downloads"].(map[string]any)
	if len(parts) != 1 || len(downloads) != 1 || parts["backup"] == nil || downloads["backup"] == nil {
		t.Fatalf("restore parts disagree with export: parts=%v downloads=%v", parts, downloads)
	}
}

func TestRelayDeviceGroupsKeepConcurrentUpdates(t *testing.T) {
	relay := &relayState{devices: map[string]*device{}, groupDevices: map[string]map[string]bool{}}
	r := httptest.NewRequest(http.MethodPost, "https://relay.example", nil)
	body := map[string]any{"deviceToken": "device-test-token"}
	snapshot, _, err := relay.registerDevice(r, body)
	if err != nil {
		t.Fatal(err)
	}
	var concurrent sync.WaitGroup
	for _, token := range []string{"first-group", "second-group"} {
		concurrent.Add(1)
		go func() {
			defer concurrent.Done()
			if err := relay.updateDeviceGroups(r, snapshot.DeviceID, map[string]any{"groupToken": token}); err != nil {
				t.Error(err)
			}
		}()
	}
	concurrent.Wait()
	actual := relay.devices[snapshot.DeviceID]
	if len(actual.GroupIDs) != 2 || len(snapshot.GroupIDs) != 0 {
		t.Fatalf("actual groups = %v, initial response = %v", actual.GroupIDs, snapshot.GroupIDs)
	}
}
