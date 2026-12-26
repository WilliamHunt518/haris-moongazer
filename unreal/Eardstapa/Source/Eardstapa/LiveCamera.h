#pragma once

#include <atomic>

#include "CoreMinimal.h"
#include "Develop.h"
#include "GameFramework/Actor.h"
#include "Optics.h"
#include "Seat.h"
#include "LiveCamera.generated.h"

struct FPane;
class ACockpit;
class AMast;
class APlace;
class AVehicle;
class FRHIGPUTextureReadback;
class UMaterialInstanceDynamic;
class UMaterialInterface;
class USceneCaptureComponent2D;
class UTextureRenderTarget2D;

/**
 * A camera on a vehicle, or on the hub's mast, with one or more feeds: the picture in one style, small beside it in another.
 *
 * It works as a real one does. It draws at even times, some 30 a second or fewer for small pictures. Each picture is of one
 * exposure and has nothing of the one before; what moves is smeared over the time that the shutter is open and no longer.
 * The graphics card draws the view once, whatever the number of feeds: lens, blur and heat. Develop.cpp makes the rest.
 *
 * Nothing here waits for the graphics card: a picture is drawn and copied with one frame, fetched with the next if it is
 * there, and made into a JPEG and sent on another thread. A picture that HARIS isn't ready for is skipped.
 */
UCLASS()
class ALiveCamera : public AActor
{
	GENERATED_BODY()

public:
	ALiveCamera();
	virtual void BeginPlay() override;
	virtual void EndPlay(const EEndPlayReason::Type Reason) override;

	/** What HARIS asks for. Wishes has at least one; SmallRate is how many small pictures a second there is room for. */
	void Want(EView InView, const FSeat::FTurn& InTurn, const TArray<FWish>& Wishes, double SmallRate);

	/** How light the picture is, in stops: as the scans. Dark is how dark it is outside, from 0 to 1. */
	void Expose(float Bias, double InDark);

	/** What kind of camera it is. Sensor draws its lens and its blur; without it there is none, and no thermal picture. */
	void Fit(const FOptics& InOptics, UMaterialInterface* Sensor);

	/** For a thermal picture: what Heat in Tools/make_look.py needs to know. */
	void Warm(double Day, double Fog, const FVector& Sun);

	bool IsThermal() const;
	bool IsSmall() const;

	/** Its feeds, for the panels of the window. */
	/** bCrewed: somebody sits in the vehicle, so that the view from there is one from a cockpit. */
	void Show(const FString& Agent, bool bCrewed, TArray<FPane>& To) const;

	/** When its next picture is due, in seconds of real time. */
	double Due() const { return Next; }

	/** Every frame, after the vehicle has moved. On is the vehicle or, without one, Mast is. Room is how many cameras may still
	    draw their pictures with this frame. Send is called from any thread with a feed's id and the body of the
	    request; when HARIS has answered, Flying of the feed goes down again, and Taken up if it took the picture. */
	void Work(const AVehicle* On, const AMast* Mast, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place, int32& Room, const decltype(FNegative::Send)& Send);

private:
	using FFeedPtr = TSharedPtr<FFeed, ESPMode::ThreadSafe>;

	/** Shared with the render thread and those that make the pictures, which may finish after this camera has gone. */
	struct FDesk
	{
		struct FTray
		{
			TUniquePtr<FRHIGPUTextureReadback> Copy;          // render thread only
			TSharedPtr<FNegative, ESPMode::ThreadSafe> Picture; // not touched while it is busy
			std::atomic<bool> bBusy = false;                  // from asking for the copy until the picture is fetched
		};
		FTray Trays[4];                                       // a copy takes a few frames, so several are on their way
		std::atomic<float> Light = -1;                        // of the newest picture, from 0 to 1
	};

	void Draw(double Now, const AVehicle* On, const AMast* Mast, const TMap<FString, TObjectPtr<AVehicle>>& All, const APlace& Place);
	void Sway(double Now, double Seconds);
	void Copy();
	void Fetch();
	double Every(const FWish& Wish) const;
	static void Report(const FFeed& Feed);

	UPROPERTY()
	TObjectPtr<USceneCaptureComponent2D> Lens;
	UPROPERTY()
	TObjectPtr<UTextureRenderTarget2D> Film;
	UPROPERTY()
	TObjectPtr<UMaterialInstanceDynamic> Sensor;
	UPROPERTY()
	TObjectPtr<ACockpit> Cockpit; // while it is in one

	TSharedPtr<FDesk, ESPMode::ThreadSafe> Desk;
	TArray<FFeedPtr> Feeds;       // the first one is the main picture
	TSharedPtr<FNegative, ESPMode::ThreadSafe> Drawn; // with this frame, to be copied at its end
	int64 Number = 0;
	FOptics Optics;
	EView View = EView::Nose;
	FSeat Seat;
	FSeat::FTurn Turn;
	double FullEvery = 1 / 30.0;  // seconds
	double SmallEvery = 1 / 5.0;
	float Bias = 0;               // stops, for the time of day
	double Opened = 0;            // and what the camera adds of itself
	double Dark = 0;
	double Drew = 0;              // when the last picture was drawn
	double Next = 0;              // when to draw the next picture, in seconds of real time

	// How the camera itself moves, for the blur
	bool bMoved = false;
	FVector LastEye = FVector::ZeroVector;
	FQuat LastWay = FQuat::Identity;
	FVector Going = FVector::ZeroVector; // centimetres a second
	FVector Spin = FVector::ZeroVector;  // degrees a second, round each of the world's axes
};
